package app.lawnchair.recents

/** Identifiant d'un composant Android (paquet + classe), sans dépendre de `ComponentName`. */
data class ComponentId(val packageName: String, val className: String)

/** Ordre des gestes pour remplacer les Récents du système par ceux de Lawnchair. */
enum class TakeoverStrategy(val id: String) {
    /**
     * Les Récents du système sont fermés d'abord, puis l'écran de Lawnchair s'ouvre sur l'appli en cours.
     * Le système joue alors son animation de retour à l'appli (environ 400 ms) : si notre écran arrive avant
     * la fin, il est repoussé derrière l'appli (le service le rouvre, mais il apparaît plus tard).
     */
    CLOSE_THEN_OPEN("close_then_open"),

    /**
     * L'écran de Lawnchair s'ouvre tout de suite, puis les Récents du système sont fermés en dessous.
     * Une fois les Récents du système installés (après le délai de confirmation), le système traite notre
     * écran comme l'appli lancée depuis les Récents : aucune animation de retour, aucun fantôme.
     */
    OPEN_THEN_CLOSE("open_then_close"),
    ;

    companion object {
        // Mesuré sur émulateur, une fois les Récents confirmés : ouvrir d'abord réussit à chaque essai et
        // affiche l'écran environ 300 ms plus tôt ; fermer d'abord échoue sur environ un essai sur trois
        // (écran repoussé derrière l'appli par la fin de l'animation de retour).
        val DEFAULT = OPEN_THEN_CLOSE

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

/** Conclusion du suivi des Récents du système après leur apparition. */
enum class OverviewVerdict {
    /** Trop tôt pour savoir : on reprend l'observation. */
    WAIT,

    /** Les Récents du système sont bien là pour de bon : on peut les remplacer. */
    CONFIRMED,

    /** Ce n'était qu'un passage (retour à l'accueil, changement d'appli) : on n'y touche pas. */
    ABORT,
}

/**
 * Distingue de vrais Récents d'un simple passage du geste. Le lanceur Pixel crée sa fenêtre des Récents dès
 * le début d'un balayage depuis le bas de l'écran, même quand l'utilisateur va seulement à l'accueil ou à
 * l'appli précédente : à ce stade rien ne dit où le geste mène. En revanche, des vrais Récents gardent le
 * focus, alors qu'un retour à l'accueil le rend à l'accueil dès que le doigt se lève.
 *
 * On considère donc les Récents comme affichés quand ils ont le focus sans interruption pendant `settleMs`.
 * S'ils ne l'ont jamais (ou s'ils le perdent), on abandonne.
 *
 * @param startMs instant de l'évènement qui a déclenché le suivi
 * @param settleMs durée pendant laquelle les Récents doivent garder le focus (0 : le premier focus suffit)
 * @param startTimeoutMs délai accordé aux Récents pour obtenir le focus
 */
class OverviewWatcher(
    private val startMs: Long,
    private val settleMs: Long,
    private val startTimeoutMs: Long = RecentsTakeover.START_TIMEOUT_MS,
) {
    private var focusedSince: Long? = null
    private var wasFocused = false

    /**
     * @param present la tâche des Récents du système existe encore
     * @param focused elle est la tâche qui a le focus
     */
    fun onSample(nowMs: Long, present: Boolean, focused: Boolean): OverviewVerdict {
        if (!present) return OverviewVerdict.ABORT
        if (focused) {
            wasFocused = true
            val since = focusedSince ?: nowMs.also { focusedSince = it }
            return if (nowMs - since >= settleMs) OverviewVerdict.CONFIRMED else OverviewVerdict.WAIT
        }
        focusedSince = null
        return when {
            // Le focus est parti ailleurs : l'accueil ou une autre appli a pris la main.
            wasFocused -> OverviewVerdict.ABORT

            nowMs - startMs >= startTimeoutMs -> OverviewVerdict.ABORT

            else -> OverviewVerdict.WAIT
        }
    }
}

/** Règles du détournement, pures pour être testées sans appareil. */
object RecentsTakeover {
    /** Pendant ce délai après un détournement, les nouveaux évènements sont ignorés (anti-boucle). */
    const val COOLDOWN_MS = 900L

    /**
     * Pause entre la fermeture des Récents du système et l'ouverture de notre écran (stratégie « fermer
     * d'abord »). À 0 ms notre démarrage est fusionné dans la transition en cours, qui ne se termine alors
     * jamais (l'appli reste rétrécie derrière nous). Le système joue ensuite son retour à l'appli, qui peut
     * repousser notre écran : le service vérifie et le rouvre au besoin.
     */
    const val CLOSE_THEN_OPEN_DELAY_MS = 150L

    /**
     * Navigation par gestes : durée pendant laquelle les Récents du système doivent garder le focus avant
     * d'être remplacés. Mesuré sur émulateur : un balayage vers l'accueil rend le focus à l'accueil au moment
     * où le doigt se lève (la durée du geste) ; un changement rapide d'appli (balayage le long du bord bas)
     * garde le focus aux Récents environ 400 ms de plus, le temps de l'animation. Un vrai maintien le garde
     * indéfiniment. Réglable par l'utilisateur (voir [SETTLE_CHOICES_MS]).
     */
    const val GESTURE_SETTLE_MS = 700L

    /** Délais proposés dans les réglages, du plus réactif au plus prudent (millisecondes). */
    val SETTLE_CHOICES_MS = listOf(450, 700, 1000)

    /** Navigation à trois boutons : aucun geste vers l'accueil à écarter, le premier focus suffit. */
    const val BUTTON_SETTLE_MS = 0L

    /** Délai accordé aux Récents du système pour obtenir le focus (mesuré : environ 60 ms). */
    const val START_TIMEOUT_MS = 700L

    /** Intervalle entre deux observations de l'état des tâches. */
    const val POLL_INTERVAL_MS = 40L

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
