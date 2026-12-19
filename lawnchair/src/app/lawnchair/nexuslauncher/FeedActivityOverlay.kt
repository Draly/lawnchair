package app.lawnchair.nexuslauncher

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.ActivityOptions
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.util.Log
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.widget.Toast
import app.lawnchair.LawnchairLauncher
import app.lawnchair.recents.PrivilegedTaskClient
import com.android.launcher3.R
import com.android.launcher3.Utilities
import com.android.launcher3.util.Executors.UI_HELPER_EXECUTOR
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayCallbacks
import com.android.systemui.plugins.shared.LauncherOverlayManager.LauncherOverlayTouchProxy
import kotlin.math.abs

/**
 * Flux Google ouvert comme une activité, en repli du service lié historique.
 *
 * Les versions récentes de l'app Google refusent le service lié `DrawerOverlayService` à tout lanceur
 * autre que le Pixel Launcher : le binder renvoyé est nul, même pour le proxy de Nova. Le Pixel Launcher
 * ouvre en réalité `MinusOneActivity`, une activité exportée. Elle exige toutefois la permission
 * `SYSTEM_APPLICATION_OVERLAY`, réservée au système, au shell et au composant Récents du système.
 *
 * On la lance donc dans sa propre tâche quand l'utilisateur tire la première page vers le flux : d'abord
 * directement (possible si Lawnchair détient la permission), sinon avec l'identité du shell grâce à
 * Shizuku, déjà utilisé pour les Récents.
 *
 * Pendant le tirage, l'écran d'accueil suit le doigt comme avec un vrai overlay (voir
 * [LauncherOverlayCallbacks.onOverlayScrollChanged]). Une fois le flux lancé, il reste en place jusqu'à ce
 * que le lanceur soit arrêté ou repris, puis revient à sa position normale.
 */
class FeedActivityOverlay(private val launcher: LawnchairLauncher) : LauncherOverlayTouchProxy {

    private var callbacks: LauncherOverlayCallbacks? = null
    private var progress = 0f
    private var flingVelocity = 0f
    private var animator: ValueAnimator? = null

    private val density = launcher.resources.displayMetrics.density
    private val rtl = Utilities.isRtl(launcher.resources)

    override fun setOverlayCallbacks(callbacks: LauncherOverlayCallbacks?) {
        this.callbacks = callbacks
    }

    override fun onFlingVelocity(velocity: Float) {
        flingVelocity = velocity
    }

    override fun onOverlayMotionEvent(ev: MotionEvent, scrollProgress: Float) {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                cancelAnimation()
                flingVelocity = 0f
            }

            MotionEvent.ACTION_MOVE -> setProgress(scrollProgress)

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onPullEnded()
        }
    }

    private fun onPullEnded() {
        val shouldOpen = FeedGesturePolicy.shouldOpen(progress, flingVelocity, rtl, density)
        flingVelocity = 0f
        if (shouldOpen) open() else animateTo(0f)
    }

    /** Lance le flux. L'écran d'accueil revient en place si le lancement est impossible. */
    fun open() {
        cancelAnimation()
        val component = resolveFeedActivity(launcher)
        if (component == null) {
            animateTo(0f)
            return
        }
        val intent = Intent(OVERLAY_ACTION)
            .setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS)
        val enterAnimation = if (rtl) R.anim.feed_activity_enter_rtl else R.anim.feed_activity_enter
        val options = ActivityOptions.makeCustomAnimation(launcher, enterAnimation, 0).toBundle()
        launch(intent, options)
    }

    /** Rend l'écran d'accueil à sa position normale, avec ou sans animation. */
    fun hide(animate: Boolean) {
        if (progress == 0f) {
            cancelAnimation()
        } else if (animate) {
            animateTo(0f)
        } else {
            cancelAnimation()
            setProgress(0f)
        }
    }

    private fun launch(intent: Intent, options: Bundle) {
        if (!directLaunchDenied) {
            try {
                launcher.startActivity(intent, options)
                return
            } catch (e: ActivityNotFoundException) {
                Log.w(TAG, "Feed activity not found: ${intent.component}", e)
                animateTo(0f)
                return
            } catch (e: SecurityException) {
                // Attendu pour un lanceur tiers : l'activité exige SYSTEM_APPLICATION_OVERLAY.
                Log.i(TAG, "Direct launch refused, switching to Shizuku: ${e.message}")
                directLaunchDenied = true
            }
        }
        launchWithShizuku(intent, options)
    }

    private fun launchWithShizuku(intent: Intent, options: Bundle) {
        UI_HELPER_EXECUTOR.execute {
            val started = PrivilegedTaskClient.obtain()
                .mapCatching { it.startActivity(intent, options) }
                .onFailure { Log.w(TAG, "Launch through Shizuku failed", it) }
                .getOrDefault(false)
            if (!started) launcher.runOnUiThread { onLaunchFailed() }
        }
    }

    private fun onLaunchFailed() {
        animateTo(0f)
        if (!hintShown) {
            hintShown = true
            Toast.makeText(launcher, R.string.feed_needs_shizuku, Toast.LENGTH_LONG).show()
        }
    }

    private fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        callbacks?.onOverlayScrollChanged(progress)
    }

    private fun animateTo(target: Float) {
        cancelAnimation()
        val from = progress
        if (from == target) return
        animator = ValueAnimator.ofFloat(from, target).apply {
            duration = (abs(target - from) * ANIMATION_MS).toLong().coerceAtLeast(MIN_ANIMATION_MS)
            interpolator = DecelerateInterpolator()
            addUpdateListener { setProgress(it.animatedValue as Float) }
            addListener(
                object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (animator === animation) animator = null
                    }
                },
            )
            start()
        }
    }

    private fun cancelAnimation() {
        animator?.cancel()
        animator = null
    }

    companion object {
        private const val TAG = "FeedActivityOverlay"
        private const val OVERLAY_ACTION = "com.android.launcher3.WINDOW_OVERLAY"
        private const val GOOGLE_PACKAGE = "com.google.android.googlequicksearchbox"
        private const val ANIMATION_MS = 250L
        private const val MIN_ANIMATION_MS = 80L

        /** Le système a déjà refusé le lancement direct : inutile de le retenter avant le prochain démarrage. */
        @Volatile
        private var directLaunchDenied = false

        /** L'indice « Shizuku requis » n'est affiché qu'une fois par démarrage. */
        @Volatile
        private var hintShown = false

        /**
         * Retrouve l'activité du flux dans l'app Google par son action plutôt que par son nom de classe,
         * pour résister à un renommage. Renvoie `null` si elle est absente, désactivée ou non exportée.
         */
        fun resolveFeedActivity(context: Context): ComponentName? {
            val query = Intent(OVERLAY_ACTION).setPackage(GOOGLE_PACKAGE)
            return context.packageManager
                .queryIntentActivities(query, 0)
                .map { it.activityInfo }
                .firstOrNull { it.exported && it.enabled }
                ?.let { ComponentName(it.packageName, it.name) }
        }

        fun isAvailable(context: Context): Boolean = resolveFeedActivity(context) != null
    }
}
