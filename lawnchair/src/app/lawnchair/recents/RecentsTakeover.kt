package app.lawnchair.recents

/** Identifiant d'un composant Android (paquet + classe), sans dépendre de `ComponentName`. */
data class ComponentId(val packageName: String, val className: String)

/** Ordre des gestes pour remplacer les Récents du système par ceux de Lawnchair. */
enum class TakeoverStrategy(val id: String) {
    /** Les Récents du système sont fermés d'abord, puis l'écran de Lawnchair s'ouvre sur l'appli en cours. */
    CLOSE_THEN_OPEN("close_then_open"),

    /** L'écran de Lawnchair s'ouvre tout de suite, puis les Récents du système sont fermés en dessous. */
    OPEN_THEN_CLOSE("open_then_close"),
    ;

    companion object {
        // Mesuré sur émulateur : ouvrir d'abord paraît plus fluide, mais l'animation des Récents du système
        // n'est alors jamais terminée et laisse un fantôme de l'appli derrière notre écran.
        val DEFAULT = CLOSE_THEN_OPEN

        fun fromId(id: String?): TakeoverStrategy = entries.firstOrNull { it.id == id } ?: DEFAULT
    }
}

/** Fenêtre qui vient de changer, telle que le service d'accessibilité la rapporte. */
data class WindowChange(val packageName: String?, val className: String?)

/** Ce que le service sait au moment où une fenêtre des Récents du système apparaît. */
data class TakeoverContext(
    val featureEnabled: Boolean,
    val shizukuReady: Boolean,
    /** Écran verrouillé : les Récents n'existent pas, on laisse le système faire. */
    val deviceLocked: Boolean,
    /** Lawnchair fournit déjà les Récents du système (QuickSwitch) : rien à détourner. */
    val lawnchairProvidesRecents: Boolean,
    /** Notre écran Récents est déjà affiché au premier plan. */
    val ownScreenShowing: Boolean,
    val strategy: TakeoverStrategy,
    val nowMs: Long,
    /** Instant du dernier détournement, ou `null` s'il n'y en a pas eu. */
    val lastTakeoverMs: Long?,
)

sealed interface TakeoverAction {
    /** Laisser les Récents du système tels quels. */
    data object Ignore : TakeoverAction

    /** Fermer les Récents du système, attendre `delayMs`, puis ouvrir notre écran. */
    data class CloseThenOpen(val delayMs: Long) : TakeoverAction

    /** Ouvrir notre écran tout de suite, puis fermer les Récents du système qui sont en dessous. */
    data object OpenThenClose : TakeoverAction

    /** Notre écran est déjà ouvert : un nouvel appui sur Récents le referme avec ceux du système. */
    data object CloseAll : TakeoverAction
}

/** Règles du détournement, pures pour être testées sans appareil. */
object RecentsTakeover {
    /** Pendant ce délai après un détournement, les nouveaux évènements sont ignorés (anti-boucle). */
    const val COOLDOWN_MS = 900L

    /**
     * Laisse au système le temps de terminer l'animation des Récents avant d'ouvrir notre écran. Sans ce
     * délai, notre démarrage est fusionné dans cette animation, qui ne se termine alors jamais (l'appli
     * reste rétrécie derrière nous). Mesuré sur émulateur : 0 ms échoue, 100 ms réussit ; marge conservée.
     */
    const val CLOSE_THEN_OPEN_DELAY_MS = 150L

    /** Lit un composant aplati (`paquet/classe` ou `paquet/.classe`). */
    fun parseComponent(flattened: String?): ComponentId? {
        val value = flattened?.trim().orEmpty()
        val slash = value.indexOf('/')
        if (slash <= 0 || slash == value.length - 1) return null
        val packageName = value.substring(0, slash)
        val rawClass = value.substring(slash + 1)
        val className = if (rawClass.startsWith('.')) packageName + rawClass else rawClass
        return ComponentId(packageName, className)
    }

    /** `true` quand la fenêtre est celle des Récents du système. */
    fun isSystemRecents(change: WindowChange, systemRecents: ComponentId?): Boolean = systemRecents != null &&
        change.packageName == systemRecents.packageName &&
        change.className == systemRecents.className

    fun decide(change: WindowChange, systemRecents: ComponentId?, context: TakeoverContext): TakeoverAction {
        if (!isSystemRecents(change, systemRecents)) return TakeoverAction.Ignore
        if (!context.featureEnabled || !context.shizukuReady) return TakeoverAction.Ignore
        if (context.deviceLocked || context.lawnchairProvidesRecents) return TakeoverAction.Ignore
        val last = context.lastTakeoverMs
        if (last != null && context.nowMs - last in 0 until COOLDOWN_MS) return TakeoverAction.Ignore
        if (context.ownScreenShowing) return TakeoverAction.CloseAll
        return when (context.strategy) {
            TakeoverStrategy.CLOSE_THEN_OPEN -> TakeoverAction.CloseThenOpen(CLOSE_THEN_OPEN_DELAY_MS)
            TakeoverStrategy.OPEN_THEN_CLOSE -> TakeoverAction.OpenThenClose
        }
    }
}
