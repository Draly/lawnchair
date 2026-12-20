package app.lawnchair.allapps.hidden

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** Pages du tiroir, dans l'ordre où le geste les parcourt. */
enum class HiddenPage {
    /** Le tiroir habituel (avec ses onglets perso/pro éventuels). */
    MAIN,

    /** Applications masquées non sécurisées. */
    HIDDEN,

    /** Applications masquées et sécurisées, atteintes par un double balayage depuis [HIDDEN]. */
    SECURED,
}

/** Axe suivant lequel défilent les listes d'applications du tiroir. */
enum class ScrollAxis {
    VERTICAL,
    HORIZONTAL,
    ;

    /** Axe du geste qui change de page : toujours perpendiculaire à l'axe de défilement. */
    val perpendicular: ScrollAxis
        get() = if (this == VERTICAL) HORIZONTAL else VERTICAL
}

/**
 * Règles pures (sans dépendance Android) de la pagination « applications masquées ».
 * Isolées pour être testées sur la JVM.
 */
object HiddenPagePlanner {

    /** Valeur de « aucun balayage mémorisé » pour [isDoubleSwipe]. */
    const val NO_SWIPE = -1L

    /**
     * Écart maximal (ms) entre le doigt levé du premier balayage et le doigt posé du second pour qu'ils
     * forment un double balayage, comme l'écart d'un double-tap. Constante unique à ajuster à l'usage.
     */
    const val DOUBLE_SWIPE_WINDOW_MS = 300L

    /**
     * Pages atteignables, dans l'ordre où le geste les parcourt.
     *
     * La page des applications masquées est le passage obligé vers les sécurisées : elle subsiste (vide) quand
     * toutes les applications masquées sont sécurisées, sinon un balayage simple mènerait directement aux
     * sécurisées. Pour le reste, une page sans application est omise.
     *
     * La page sécurisée n'est atteignable que si [securedUnlocked] : double balayage en cours ou réussi, ou
     * page déjà affichée.
     */
    fun pages(hasHidden: Boolean, hasSecured: Boolean, securedUnlocked: Boolean): List<HiddenPage> = buildList {
        add(HiddenPage.MAIN)
        if (hasHidden || hasSecured) add(HiddenPage.HIDDEN)
        if (hasSecured && securedUnlocked) add(HiddenPage.SECURED)
    }

    /**
     * Indique si un balayage dont le doigt se pose à [downTime] forme un double balayage avec le précédent,
     * terminé (doigt levé) à [previousSwipeEnd].
     *
     * @param previousSwipeEnd heure de fin du premier balayage, ou [NO_SWIPE] s'il n'y en a pas
     * @param downTime heure à laquelle le doigt du second balayage se pose
     * @param window écart maximal toléré (borne incluse), en millisecondes
     */
    fun isDoubleSwipe(previousSwipeEnd: Long, downTime: Long, window: Long = DOUBLE_SWIPE_WINDOW_MS): Boolean {
        if (previousSwipeEnd == NO_SWIPE) return false
        return downTime - previousSwipeEnd in 0..window
    }

    /** Page à conserver quand l'ensemble des pages change (ex. la dernière app d'une page est supprimée). */
    fun resolve(current: HiddenPage, pages: List<HiddenPage>): HiddenPage = when {
        current in pages -> current
        current == HiddenPage.SECURED && HiddenPage.HIDDEN in pages -> HiddenPage.HIDDEN
        else -> HiddenPage.MAIN
    }

    /**
     * Indique si le geste en cours peut démarrer un changement de page.
     *
     * Depuis la page principale, seul le sens « vers les pages suivantes » est pris en charge, et
     * seulement quand les onglets perso/pro n'ont plus de page à parcourir (sinon le balayage appartient
     * à ces onglets). Depuis une page masquée, les deux sens appartiennent au geste (vers l'avant depuis la
     * dernière page atteignable, la page rebondit).
     */
    fun canStartDrag(
        pageIndex: Int,
        pageCount: Int,
        towardNext: Boolean,
        mainCanScrollForward: Boolean,
    ): Boolean {
        if (pageCount <= 1) return false
        if (pageIndex > 0) return true
        return towardNext && !mainCanScrollForward
    }

    /**
     * Page visée au relâchement.
     *
     * @param position position fractionnaire courante (en pages)
     * @param startIndex page de départ du geste
     * @param forwardVelocity vitesse en px/s, positive vers les pages suivantes
     * @param flingThreshold vitesse (px/s) à partir de laquelle le geste est un « jet »
     */
    fun settleIndex(
        position: Float,
        startIndex: Int,
        forwardVelocity: Float,
        flingThreshold: Float,
        pageCount: Int,
    ): Int {
        val target = if (abs(forwardVelocity) >= flingThreshold) {
            startIndex + if (forwardVelocity > 0f) 1 else -1
        } else {
            position.roundToInt()
        }
        // Une page à la fois : un balayage = une page.
        return target.coerceIn(max(0, startIndex - 1), min(pageCount - 1, startIndex + 1))
    }

    /** Position pendant le glissement : bornée à ±1 page du départ, avec résistance en bout de course. */
    fun dragPosition(raw: Float, startIndex: Int, pageCount: Int, resistance: Float = 0.3f): Float {
        val bounded = raw.coerceIn(startIndex - 1f, startIndex + 1f)
        val last = (pageCount - 1).toFloat()
        return when {
            bounded < 0f -> bounded * resistance
            bounded > last -> last + (bounded - last) * resistance
            else -> bounded
        }
    }
}
