package app.lawnchair.recents

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import app.lawnchair.preferences.PreferenceManager
import app.lawnchair.ui.theme.LawnchairTheme
import java.lang.ref.WeakReference

/**
 * Écran Récents de Lawnchair pour les appareils sans root. Il s'ouvre par-dessus l'appli en cours
 * (fenêtre translucide) quand le service d'accessibilité détecte les Récents du système, et lit les
 * tâches par Shizuku. Il ne vit que le temps de la consultation : dès qu'il quitte l'écran, il se ferme.
 */
class ShizukuRecentsActivity : ComponentActivity() {
    private val viewModel by viewModels<ShizukuRecentsViewModel>()
    private var createdAt = 0L
    private var finishingFromStop = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        createdAt = SystemClock.uptimeMillis()
        instance = WeakReference(this)
        enableEdgeToEdge()
        applyBackgroundBlur()
        ShizukuBridge.start()
        if (savedInstanceState == null) viewModel.load()
        setContent {
            LawnchairTheme {
                ShizukuRecentsScreen(viewModel = viewModel, onClose = ::finish)
            }
        }
    }

    /**
     * Quand le fond est translucide, l'appli en cours reste visible derrière les cartes : on la floute
     * (Android 12 et plus, si le système autorise le flou entre fenêtres) pour que les cartes se détachent.
     */
    private fun applyBackgroundBlur() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        if (!PreferenceManager.getInstance(this).recentsTranslucentBackground.get()) return
        window.setBackgroundBlurRadius((BLUR_RADIUS_DP * resources.displayMetrics.density).toInt())
    }

    /**
     * Un second appui sur Récents pendant que l'écran est ouvert le referme, comme sur Android. Une instance
     * restée en arrière-plan (repoussée derrière l'appli) n'est pas « ouverte » : on la rafraîchit.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (showing) {
            if (SystemClock.uptimeMillis() - createdAt > TOGGLE_GRACE_MS) finish()
        } else {
            createdAt = SystemClock.uptimeMillis()
            viewModel.load()
        }
    }

    override fun onStart() {
        super.onStart()
        showing = true
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        handledByUser = true
    }

    override fun onStop() {
        showing = false
        super.onStop()
        // Quitter l'écran (Accueil, autre appli, partage…) termine la consultation.
        if (!isChangingConfigurations) {
            finishingFromStop = true
            finish()
        }
    }

    override fun finish() {
        // Retour, carte touchée, second appui… : tout ce qui ferme l'écran sans passer par onStop est voulu.
        if (!finishingFromStop) handledByUser = true
        Log.i(TAG, "Écran Récents fermé (${if (finishingFromStop) "plus visible" else "demandé"}) par ${closingCaller()}")
        super.finish()
    }

    /** Les appelants de `finish()`, pour savoir qui a refermé l'écran quand on ne s'y attendait pas. */
    private fun closingCaller(): String = Throwable().stackTrace
        .drop(2)
        .take(4)
        .joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}" }

    override fun onDestroy() {
        if (instance?.get() === this) instance = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ShizukuRecentsActivity"
        private const val TOGGLE_GRACE_MS = 700L
        private const val BLUR_RADIUS_DP = 32

        @Volatile
        private var showing = false

        @Volatile
        private var handledByUser = false

        private var instance: WeakReference<ShizukuRecentsActivity>? = null

        /** `true` quand l'écran est affiché au premier plan. */
        val isShowing: Boolean get() = showing

        /**
         * `true` si, depuis la dernière ouverture, l'utilisateur a touché l'écran ou l'a fermé lui-même :
         * s'il n'est plus là, ce n'est pas un accident à réparer.
         */
        val wasHandledByUser: Boolean get() = handledByUser

        /** Referme l'écran s'il est ouvert. */
        fun close() {
            instance?.get()?.finish()
        }

        fun createIntent(context: Context): Intent = Intent(context, ShizukuRecentsActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

        /** Ouvre l'écran. Retourne `false` si le système refuse de lancer l'activité. */
        fun start(context: Context): Boolean = try {
            handledByUser = false
            context.startActivity(createIntent(context))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Impossible d'ouvrir l'écran Récents", e)
            false
        }
    }
}
