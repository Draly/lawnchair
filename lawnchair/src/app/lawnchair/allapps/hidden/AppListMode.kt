package app.lawnchair.allapps.hidden

/**
 * Sous-ensemble d'applications affiché par une liste du tiroir.
 *
 * Le tiroir comporte trois listes « A-Z » qui se partagent les applications installées :
 *  - [MAIN] : la liste habituelle, sans les applications masquées ;
 *  - [HIDDEN_PLAIN] : les applications masquées **non** sécurisées (premier balayage) ;
 *  - [HIDDEN_SECURED] : les applications masquées **et** sécurisées (second balayage).
 *
 * Une application « sécurisée » mais non masquée reste dans la liste principale : seul son lancement
 * est protégé par l'authentification de l'appareil.
 */
enum class AppListMode {
    MAIN,
    HIDDEN_PLAIN,
    HIDDEN_SECURED,
    ;

    /** `true` pour les deux pages « apps masquées » (hors liste principale). */
    val isHiddenPage: Boolean get() = this != MAIN

    /** Indique si une application ayant ces attributs doit apparaître dans cette liste. */
    fun accepts(hidden: Boolean, secured: Boolean): Boolean = when (this) {
        MAIN -> !hidden
        HIDDEN_PLAIN -> hidden && !secured
        HIDDEN_SECURED -> hidden && secured
    }
}
