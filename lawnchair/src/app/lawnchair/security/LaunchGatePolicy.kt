package app.lawnchair.security

/** Capacité de l'appareil à authentifier l'utilisateur (empreinte, visage, code ou schéma de verrouillage). */
enum class AuthAvailability {
    /** Un verrouillage d'écran sécurisé est configuré et l'authentification est possible. */
    READY,

    /** Aucun verrouillage d'écran sécurisé n'est configuré : il n'y a rien à vérifier. */
    NO_SECURE_LOCK,

    /** Un verrouillage existe mais l'authentification est impossible pour l'instant (capteur, mise à jour requise…). */
    UNAVAILABLE,
}

/** Décision prise avant de lancer une application sécurisée. */
enum class GateDecision {
    /** Lancer sans condition. */
    ALLOW,

    /** Demander l'authentification, puis lancer seulement en cas de succès. */
    AUTHENTICATE,

    /** Lancer, mais prévenir que rien ne protège l'application (aucun verrouillage d'écran configuré). */
    ALLOW_UNPROTECTED,

    /** Ne pas lancer : l'authentification est requise mais impossible pour l'instant. */
    DENY,
}

/**
 * Règle (pure, sans dépendance Android) qui décide si un lancement ou le retrait d'une protection
 * passe par l'authentification de l'appareil.
 */
object LaunchGatePolicy {

    /**
     * @param needsLauncherAuth l'application est protégée par le launcher lui-même (drapeau interne et
     * verrou natif d'Android indisponible). Quand Android impose lui-même le verrou, rien à faire ici.
     */
    fun forLaunch(needsLauncherAuth: Boolean, availability: AuthAvailability): GateDecision = when {
        !needsLauncherAuth -> GateDecision.ALLOW
        availability == AuthAvailability.READY -> GateDecision.AUTHENTICATE
        availability == AuthAvailability.NO_SECURE_LOCK -> GateDecision.ALLOW_UNPROTECTED
        else -> GateDecision.DENY
    }

    /** Retirer la protection d'une application exige la même authentification que son lancement. */
    fun forRemovingProtection(availability: AuthAvailability): GateDecision = forLaunch(needsLauncherAuth = true, availability = availability)
}
