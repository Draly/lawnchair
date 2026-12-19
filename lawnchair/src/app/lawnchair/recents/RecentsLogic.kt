package app.lawnchair.recents

/**
 * Tâche récente sous une forme indépendante d'Android, pour que les règles de l'écran Récents
 * restent testables sur JVM.
 */
data class RecentTaskEntry(
    /** Identifiant à fournir au système pour lancer ou fermer la tâche. */
    val taskId: Int,
    val packageName: String,
    val className: String?,
    val userId: Int,
    val lastActiveTime: Long,
    /** `false` pour une tâche conservée sur disque dont le processus n'existe plus. */
    val isRunning: Boolean,
    /** Tâche de l'écran d'accueil ou des Récents du système : jamais affichée. */
    val isHomeOrRecents: Boolean,
    val label: String? = null,
    /** Couleur de fond annoncée par l'application (ARGB), utilisée tant que l'aperçu n'est pas prêt. */
    val backgroundColor: Int? = null,
)

/** Actions de la barre de l'écran Récents ; les identifiants sont ceux de `pref_recentActionOrder`. */
enum class RecentAction(val id: Int) {
    SCREENSHOT(0),
    SHARE(1),
    LENS(2),
    LOCK(3),
    CLEAR_ALL(4),
    ;

    companion object {
        fun fromId(id: Int): RecentAction? = entries.firstOrNull { it.id == id }
    }
}

object RecentsLogic {
    const val MAX_TASKS = 25
    const val DEFAULT_ACTION_ORDER = "0,1,2,3,4"

    private const val DISMISS_DISTANCE_RATIO = 0.25f
    private const val FLING_MIN_DISTANCE_RATIO = 0.04f
    private const val FLING_VELOCITY = 1500f

    /**
     * Tâches à montrer : l'ordre du système (plus récente d'abord) est conservé ; on retire
     * l'accueil, les Récents du système, notre propre écran et les doublons.
     */
    fun visibleTasks(
        raw: List<RecentTaskEntry>,
        excludedClassNames: Set<String>,
        maxCount: Int = MAX_TASKS,
    ): List<RecentTaskEntry> = raw.asSequence()
        .filterNot { it.isHomeOrRecents }
        .filterNot { it.className != null && it.className in excludedClassNames }
        .distinctBy { it.taskId }
        .take(maxCount.coerceAtLeast(0))
        .toList()

    /** Tâches fermées par « Tout effacer » : toutes sauf celles que l'utilisateur a verrouillées. */
    fun clearAllTargets(
        tasks: List<RecentTaskEntry>,
        isLocked: (RecentTaskEntry) -> Boolean,
    ): List<RecentTaskEntry> = tasks.filterNot(isLocked)

    /**
     * Actions à afficher, dans l'ordre choisi dans les réglages. Une liste illisible redonne l'ordre
     * par défaut, pour ne jamais priver l'utilisateur de la barre d'actions.
     */
    fun orderedActions(orderCsv: String, enabled: Set<RecentAction>): List<RecentAction> {
        fun parse(csv: String) = csv.split(',')
            .mapNotNull { it.trim().toIntOrNull() }
            .mapNotNull(RecentAction::fromId)
            .distinct()
        val order = parse(orderCsv).ifEmpty { parse(DEFAULT_ACTION_ORDER) }
        return order.filter { it in enabled }
    }

    /**
     * Une carte tirée vers le haut est fermée quand elle a parcouru assez de chemin, ou quand elle
     * est lancée assez vite après un court déplacement.
     *
     * @param dragOffsetPx déplacement vertical (négatif = vers le haut)
     * @param flingVelocityPxPerSec vitesse verticale au relâchement (négative = vers le haut)
     */
    fun shouldDismiss(dragOffsetPx: Float, flingVelocityPxPerSec: Float, cardHeightPx: Float): Boolean {
        if (cardHeightPx <= 0f || dragOffsetPx >= 0f) return false
        val travelled = -dragOffsetPx / cardHeightPx
        val fastFling = -flingVelocityPxPerSec >= FLING_VELOCITY && travelled >= FLING_MIN_DISTANCE_RATIO
        return travelled >= DISMISS_DISTANCE_RATIO || fastFling
    }

    /** Index à conserver au centre après la fermeture de la carte `removedIndex`. */
    fun indexAfterRemoval(currentIndex: Int, removedIndex: Int, newSize: Int): Int {
        if (newSize <= 0) return 0
        val shifted = if (removedIndex < currentIndex) currentIndex - 1 else currentIndex
        return shifted.coerceIn(0, newSize - 1)
    }
}
