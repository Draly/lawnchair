package app.lawnchair.nexuslauncher

/**
 * Décide si un tirage au-delà de la première page d'accueil doit ouvrir le flux Google.
 *
 * Logique pure, séparée du code de vue pour pouvoir être testée sans Android. Comme pour le
 * changement de page, un geste rapide prime sur la distance parcourue.
 */
object FeedGesturePolicy {

    /** Part de la largeur de l'écran dont il faut tirer la page pour qu'un relâchement ouvre le flux. */
    const val OPEN_PROGRESS = 0.25f

    /** Vitesse minimale (dp/s) d'un geste qui impose la décision, vers le flux ou à l'opposé. */
    const val FLING_VELOCITY_DP = 450f

    /**
     * @param progress distance tirée, entre 0 et 1 (part de la largeur de l'écran)
     * @param velocityPx vitesse du doigt en px/s au relâchement, positive vers la droite
     * @param rtl vrai pour une mise en page de droite à gauche (le flux se trouve alors à droite)
     * @param density densité de l'écran, pour convertir le seuil de vitesse de dp en px
     */
    fun shouldOpen(progress: Float, velocityPx: Float, rtl: Boolean, density: Float): Boolean {
        if (progress <= 0f) return false
        val towardFeed = if (rtl) -velocityPx else velocityPx
        val flingThreshold = FLING_VELOCITY_DP * density
        return when {
            towardFeed >= flingThreshold -> true
            towardFeed <= -flingThreshold -> false
            else -> progress >= OPEN_PROGRESS
        }
    }
}
