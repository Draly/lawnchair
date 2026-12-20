package app.lawnchair.allapps.hidden

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

/**
 * Geste qui révèle les pages d'applications masquées du tiroir.
 *
 * Le tiroir défile suivant [scrollAxis] (verticalement aujourd'hui) ; le changement de page se fait
 * par un balayage suivant l'axe **perpendiculaire** (horizontal aujourd'hui). Les pages sont alignées
 * dans l'ordre [HiddenPage.MAIN] → [HiddenPage.HIDDEN] → [HiddenPage.SECURED]. Un balayage change
 * d'une seule page : celui qui part du tiroir principal révèle les apps masquées.
 *
 * Les apps masquées sécurisées ne s'ouvrent pas par un simple balayage de plus : il faut, depuis la page
 * des apps masquées, un **double balayage**. Un premier balayage vers l'avant fait seulement rebondir la
 * page ; si un second commence moins de [HiddenPagePlanner.DOUBLE_SWIPE_WINDOW_MS] après la fin du premier,
 * la page sécurisée se déverrouille et suit le doigt. Le balayage qui ouvre la page masquée ne compte pas
 * dans le double. En écriture de droite à gauche, l'ordre est inversé.
 *
 * Cette classe ne connaît pas le tiroir : elle pilote les vues fournies par le [Host] en les
 * translatant, et lui notifie les changements d'état.
 */
class HiddenAppsPager @JvmOverloads constructor(
    private val host: Host,
    scrollAxis: ScrollAxis = ScrollAxis.VERTICAL,
) {

    /** Pont vers le tiroir. */
    interface Host {
        /** Vue du tiroir (dimensions, sens d'écriture, contexte). */
        fun getContainer(): View

        /** Vue de la page, ou `null` si elle n'existe pas. */
        fun getPageView(page: HiddenPage): View?

        /**
         * Vues qui appartiennent à la page principale sans en être le contenu (l'en-tête flottant avec les
         * suggestions et les onglets) : elles glissent avec elle pour ne pas rester au-dessus des pages masquées.
         */
        fun getMainCompanionViews(): List<View>

        /** `true` si la page contient au moins une application. */
        fun hasContent(page: HiddenPage): Boolean

        /** `true` si le tiroir est ouvert, hors recherche, et que la fonction est activée. */
        fun isGestureAllowed(): Boolean

        /** `true` si la page principale (onglets perso/pro) a encore une page à parcourir vers l'avant. */
        fun mainCanScrollForward(): Boolean

        /** La page affichée vient de changer ou de se stabiliser. */
        fun onPageSettled(page: HiddenPage)

        /** Le geste ou l'animation démarre ([moving] = `true`) ou se termine. */
        fun onMovingChanged(moving: Boolean)
    }

    private val swipeAxis = scrollAxis.perpendicular
    private val horizontal = swipeAxis == ScrollAxis.HORIZONTAL

    private val viewConfiguration = ViewConfiguration.get(host.getContainer().context)
    private val touchSlop = viewConfiguration.scaledTouchSlop
    private val maxFlingVelocity = viewConfiguration.scaledMaximumFlingVelocity.toFloat()
    private val flingThreshold = FLING_THRESHOLD_DP * host.getContainer().resources.displayMetrics.density

    /** Page affichée (ou visée si une animation est en cours). */
    var currentPage: HiddenPage = HiddenPage.MAIN
        private set

    /** Position fractionnaire, exprimée en index dans la liste des pages disponibles. */
    private var position = 0f

    private var tracking = false
    private var dragging = false
    private var downAlong = 0f
    private var downCross = 0f
    private var downTime = 0L
    private var lastAlong = 0f
    private var dragRaw = 0f
    private var dragStartIndex = 0
    private var dragStartPage = HiddenPage.MAIN
    private var dragTowardNext = false
    private var velocityTracker: VelocityTracker? = null
    private var animator: ValueAnimator? = null

    /**
     * `true` quand la page sécurisée est atteignable par le geste en cours (double balayage réussi). Le
     * déverrouillage ne vaut que pour un geste : il est retiré à la fin de l'animation ([finishSettle]).
     */
    private var securedUnlocked = false

    /**
     * Heure de fin du dernier balayage vers l'avant « à vide » sur la page masquée (premier balayage d'un
     * double balayage), ou [HiddenPagePlanner.NO_SWIPE].
     */
    private var lastForwardSwipeEnd = HiddenPagePlanner.NO_SWIPE

    /** `true` quand l'animation en cours ramène à la page de départ (rebond) : un nouveau geste peut l'interrompre. */
    private var bouncing = false

    fun isDragging() = dragging

    /** `true` quand une page « masquée » est affichée : le bouton Retour doit d'abord revenir à la principale. */
    fun isAwayFromMain() = currentPage != HiddenPage.MAIN

    /** Vue de la page masquée affichée, ou `null` quand la page principale est affichée. */
    fun getCurrentPageView(): View? = if (currentPage == HiddenPage.MAIN) null else host.getPageView(currentPage)

    private fun pages() = HiddenPagePlanner.pages(
        hasHidden = host.hasContent(HiddenPage.HIDDEN),
        hasSecured = host.hasContent(HiddenPage.SECURED),
        securedUnlocked = securedUnlocked || currentPage == HiddenPage.SECURED,
    )

    // --- Géométrie ---------------------------------------------------------------------------

    private fun containerSize(): Float {
        val container = host.getContainer()
        return (if (horizontal) container.width else container.height).toFloat()
    }

    private fun along(ev: MotionEvent) = if (horizontal) ev.x else ev.y

    private fun cross(ev: MotionEvent) = if (horizontal) ev.y else ev.x

    /** `+1` quand les pages suivantes sont du côté « positif » de l'axe, `-1` en écriture de droite à gauche. */
    private fun forwardSign(): Float = if (horizontal && host.getContainer().layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f

    private fun setOffset(view: View, px: Float) {
        if (horizontal) view.translationX = px else view.translationY = px
    }

    /** Positionne chaque page suivant [newPosition] (index fractionnaire). */
    private fun setPosition(newPosition: Float) {
        position = newPosition
        val pages = pages()
        val size = containerSize()
        val sign = forwardSign()
        for (page in HiddenPage.values()) {
            val view = host.getPageView(page) ?: continue
            val index = pages.indexOf(page)
            if (index < 0) {
                setOffset(view, 0f)
                if (page != HiddenPage.MAIN) view.visibility = View.GONE
                continue
            }
            val offset = index - newPosition
            setOffset(view, offset * size * sign)
            // Seules les pages (au moins en partie) à l'écran sont affichées.
            if (page != HiddenPage.MAIN) {
                view.visibility = if (abs(offset) < 1f) View.VISIBLE else View.GONE
            } else {
                host.getMainCompanionViews().forEach { setOffset(it, offset * size * sign) }
            }
        }
    }

    // --- Interception du geste ---------------------------------------------------------------

    /** À appeler depuis `onInterceptTouchEvent` du tiroir, **après** la logique existante. */
    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // Le rebond d'un premier balayage « à vide » ne doit pas faire perdre le second du double balayage.
                if (bouncing && animator != null) cancelBounce()
                tracking = !dragging && animator == null && host.isGestureAllowed() && pages().size > 1
                if (tracking) {
                    downAlong = along(ev)
                    downCross = cross(ev)
                    downTime = ev.eventTime
                    recycleVelocityTracker()
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                }
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragging) return true
                if (!tracking) return false
                velocityTracker?.addMovement(ev)
                val deltaAlong = along(ev) - downAlong
                val deltaCross = cross(ev) - downCross
                if (abs(deltaAlong) > touchSlop && abs(deltaAlong) > abs(deltaCross) * AXIS_DOMINANCE) {
                    if (startDrag(ev, deltaAlong)) return true
                    tracking = false
                } else if (abs(deltaCross) > touchSlop && abs(deltaCross) >= abs(deltaAlong)) {
                    // Le défilement de la liste l'emporte : on ne touche plus à ce geste.
                    tracking = false
                }
            }

            MotionEvent.ACTION_POINTER_DOWN -> tracking = false

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                if (!dragging) recycleVelocityTracker()
            }
        }
        return dragging
    }

    private fun startDrag(ev: MotionEvent, deltaAlong: Float): Boolean {
        val towardNext = -deltaAlong * forwardSign() > 0f
        // Double balayage : sur la page masquée, un balayage vers l'avant qui suit de près le précédent
        // déverrouille la page sécurisée pour la durée de ce geste.
        securedUnlocked = currentPage == HiddenPage.HIDDEN && towardNext &&
            HiddenPagePlanner.isDoubleSwipe(lastForwardSwipeEnd, downTime)
        val pages = pages()
        val index = pages.indexOf(currentPage).coerceAtLeast(0)
        if (!HiddenPagePlanner.canStartDrag(index, pages.size, towardNext, host.mainCanScrollForward())) {
            securedUnlocked = false
            return false
        }
        dragging = true
        tracking = false
        dragStartIndex = index
        dragStartPage = currentPage
        dragTowardNext = towardNext
        dragRaw = index.toFloat()
        lastAlong = along(ev)
        host.getContainer().parent?.requestDisallowInterceptTouchEvent(true)
        host.onMovingChanged(true)
        return true
    }

    /** À appeler depuis `onTouchEvent` du tiroir quand [isDragging] est vrai. */
    fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!dragging) return false
        velocityTracker?.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> followFinger(along(ev))

            MotionEvent.ACTION_UP -> {
                // Le doigt se lève : sa dernière position compte aussi.
                followFinger(along(ev))
                endDrag(ev, cancelled = false)
            }

            MotionEvent.ACTION_CANCEL -> endDrag(ev, cancelled = true)
        }
        return true
    }

    private fun followFinger(current: Float) {
        val delta = current - lastAlong
        lastAlong = current
        dragRaw -= delta * forwardSign() / containerSize().coerceAtLeast(1f)
        setPosition(HiddenPagePlanner.dragPosition(dragRaw, dragStartIndex, pages().size))
    }

    private fun endDrag(ev: MotionEvent, cancelled: Boolean) {
        var forwardVelocity = 0f
        val tracker = velocityTracker
        if (!cancelled) {
            if (tracker != null) {
                tracker.computeCurrentVelocity(1000, maxFlingVelocity)
                val velocity = if (horizontal) tracker.xVelocity else tracker.yVelocity
                forwardVelocity = -velocity * forwardSign()
            }
            if (forwardVelocity == 0f) {
                // Le suivi de vitesse n'a pas pu conclure (événements espacés de plus de 40 ms par un à-coup
                // d'affichage, par exemple) : un balayage court mais rapide ne doit pas être perdu pour autant.
                // On retient alors la vitesse moyenne de tout le geste.
                val elapsed = ev.eventTime - downTime
                if (elapsed in 1..MAX_AVERAGE_GESTURE_MS) {
                    forwardVelocity = (-(along(ev) - downAlong) * forwardSign() * 1000f / elapsed)
                        .coerceIn(-maxFlingVelocity, maxFlingVelocity)
                }
            }
        }
        recycleVelocityTracker()
        dragging = false
        val pages = pages()
        val target = HiddenPagePlanner.settleIndex(position, dragStartIndex, forwardVelocity, flingThreshold, pages.size)
        // Un balayage vers l'avant parti de la page masquée et resté dessus (rebond, ou page sécurisée abandonnée
        // en route) est le premier balayage d'un éventuel double balayage : on retient l'heure de son doigt levé.
        val reachedPage = pages.getOrElse(target) { HiddenPage.MAIN }
        val forwardSwipeFromHidden = !cancelled && dragTowardNext &&
            dragStartPage == HiddenPage.HIDDEN && reachedPage == HiddenPage.HIDDEN
        lastForwardSwipeEnd = if (forwardSwipeFromHidden) ev.eventTime else HiddenPagePlanner.NO_SWIPE
        settle(target, animate = true)
    }

    // --- Changements d'état ------------------------------------------------------------------

    /**
     * Retourne à la page principale (fermeture du tiroir, début de recherche, changement d'onglet,
     * bouton Retour…).
     */
    fun reset(animate: Boolean) {
        tracking = false
        // Plus de premier balayage en attente ; le déverrouillage de la page sécurisée, lui, est retiré à la fin
        // du retour (finishSettle), pour ne pas la faire disparaître d'un coup pendant une animation.
        lastForwardSwipeEnd = HiddenPagePlanner.NO_SWIPE
        if (dragging) {
            dragging = false
            recycleVelocityTracker()
        }
        if (currentPage == HiddenPage.MAIN && position == 0f && animator == null) return
        settle(0, animate)
    }

    /** À appeler quand le contenu d'une page masquée change (une page peut apparaître ou disparaître). */
    fun onContentChanged() {
        if (dragging || animator != null) return
        val pages = pages()
        val resolved = HiddenPagePlanner.resolve(currentPage, pages)
        val changed = resolved != currentPage
        currentPage = resolved
        setPosition(pages.indexOf(resolved).toFloat())
        if (changed) host.onPageSettled(resolved)
    }

    private fun settle(index: Int, animate: Boolean) {
        val pages = pages()
        val page = pages.getOrElse(index) { HiddenPage.MAIN }
        // Retour à la page de départ (balayage « à vide » ou geste abandonné) : un nouveau geste peut interrompre
        // l'animation.
        bouncing = animate && page == currentPage
        currentPage = page
        val target = pages.indexOf(page).toFloat()
        animator?.cancel()
        animator = null
        if (!animate || containerSize() <= 0f || abs(position - target) < 0.001f) {
            finishSettle(target)
            return
        }
        val settleAnimator = ValueAnimator.ofFloat(position, target)
        settleAnimator.duration = (SETTLE_DURATION_MS * abs(target - position).coerceIn(0.4f, 1f)).toLong()
        settleAnimator.interpolator = DecelerateInterpolator(1.5f)
        settleAnimator.addUpdateListener { setPosition(it.animatedValue as Float) }
        settleAnimator.addListener(object : AnimatorListenerAdapter() {
            private var canceled = false

            override fun onAnimationCancel(animation: Animator) {
                canceled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (animator === settleAnimator) animator = null
                if (!canceled) finishSettle(target)
            }
        })
        animator = settleAnimator
        settleAnimator.start()
    }

    private fun finishSettle(target: Float) {
        // Le déverrouillage ne vaut que pour un geste : sauf si elle est affichée, la page sécurisée redevient
        // inatteignable et ses vues retrouvent leur état de repos.
        securedUnlocked = false
        bouncing = false
        val settledIndex = pages().indexOf(currentPage)
        setPosition(if (settledIndex >= 0) settledIndex.toFloat() else target)
        host.onMovingChanged(false)
        host.onPageSettled(currentPage)
    }

    /** Interrompt le rebond en cours et replace les pages au repos. */
    private fun cancelBounce() {
        animator?.cancel()
        animator = null
        finishSettle(pages().indexOf(currentPage).coerceAtLeast(0).toFloat())
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private companion object {
        /** Durée maximale de l'animation de changement de page. */
        const val SETTLE_DURATION_MS = 280L

        /** Vitesse (dp/s) à partir de laquelle un balayage est un « jet » qui change de page. */
        const val FLING_THRESHOLD_DP = 400f

        /** Le geste doit être nettement plus long sur l'axe de changement de page que sur l'autre. */
        const val AXIS_DOMINANCE = 1.5f

        /** Durée maximale d'un geste dont on retient la vitesse moyenne quand la vitesse instantanée est inconnue. */
        const val MAX_AVERAGE_GESTURE_MS = 500L
    }
}
