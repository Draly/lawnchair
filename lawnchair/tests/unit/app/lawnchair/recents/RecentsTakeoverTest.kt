package app.lawnchair.recents

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecentsTakeoverTest {

    private val systemRecents = ComponentId(
        packageName = "com.google.android.apps.nexuslauncher",
        className = "com.android.quickstep.RecentsActivity",
    )
    private val recentsWindow = WindowChange(systemRecents.packageName, systemRecents.className)

    private fun context(
        featureEnabled: Boolean = true,
        shizukuReady: Boolean = true,
        deviceLocked: Boolean = false,
        lawnchairProvidesRecents: Boolean = false,
        ownScreenShowing: Boolean = false,
        strategy: TakeoverStrategy = TakeoverStrategy.CLOSE_THEN_OPEN,
        nowMs: Long = 10_000L,
        lastTakeoverMs: Long? = null,
    ) = TakeoverContext(
        featureEnabled = featureEnabled,
        shizukuReady = shizukuReady,
        deviceLocked = deviceLocked,
        lawnchairProvidesRecents = lawnchairProvidesRecents,
        ownScreenShowing = ownScreenShowing,
        strategy = strategy,
        nowMs = nowMs,
        lastTakeoverMs = lastTakeoverMs,
    )

    private fun decide(context: TakeoverContext, change: WindowChange = recentsWindow) =
        RecentsTakeover.decide(change, systemRecents, context)

    @Test
    fun `un composant aplati est lu avec son paquet et sa classe`() {
        val parsed = RecentsTakeover.parseComponent(
            "com.google.android.apps.nexuslauncher/com.android.quickstep.RecentsActivity",
        )

        assertThat(parsed).isEqualTo(systemRecents)
    }

    @Test
    fun `une classe abregee est completee par le paquet`() {
        val parsed = RecentsTakeover.parseComponent("com.example.app/.RecentsActivity")

        assertThat(parsed).isEqualTo(ComponentId("com.example.app", "com.example.app.RecentsActivity"))
    }

    @Test
    fun `un composant mal forme est refuse`() {
        assertThat(RecentsTakeover.parseComponent(null)).isNull()
        assertThat(RecentsTakeover.parseComponent("")).isNull()
        assertThat(RecentsTakeover.parseComponent("sans-barre")).isNull()
        assertThat(RecentsTakeover.parseComponent("/classe")).isNull()
        assertThat(RecentsTakeover.parseComponent("paquet/")).isNull()
    }

    @Test
    fun `seule la fenetre des Recents du systeme est reconnue`() {
        val otherClass = WindowChange(systemRecents.packageName, "com.android.launcher3.Launcher")
        val otherPackage = WindowChange("com.example.app", systemRecents.className)

        assertThat(RecentsTakeover.isSystemRecents(recentsWindow, systemRecents)).isTrue()
        assertThat(RecentsTakeover.isSystemRecents(otherClass, systemRecents)).isFalse()
        assertThat(RecentsTakeover.isSystemRecents(otherPackage, systemRecents)).isFalse()
        assertThat(RecentsTakeover.isSystemRecents(recentsWindow, null)).isFalse()
    }

    @Test
    fun `une autre fenetre est ignoree`() {
        val action = decide(context(), WindowChange("com.example.app", "com.example.app.Main"))

        assertThat(action).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `la fonction desactivee ne detourne rien`() {
        assertThat(decide(context(featureEnabled = false))).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `sans Shizuku pret on laisse les Recents du systeme`() {
        assertThat(decide(context(shizukuReady = false))).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `ecran verrouille on laisse faire le systeme`() {
        assertThat(decide(context(deviceLocked = true))).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `quand Lawnchair fournit deja les Recents on ne detourne pas`() {
        assertThat(decide(context(lawnchairProvidesRecents = true))).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `la strategie fermer puis ouvrir attend avant d ouvrir`() {
        val action = decide(context(strategy = TakeoverStrategy.CLOSE_THEN_OPEN))

        assertThat(action).isEqualTo(TakeoverAction.CloseThenOpen(RecentsTakeover.CLOSE_THEN_OPEN_DELAY_MS))
    }

    @Test
    fun `la strategie ouvrir puis fermer ouvre tout de suite`() {
        assertThat(decide(context(strategy = TakeoverStrategy.OPEN_THEN_CLOSE))).isEqualTo(TakeoverAction.OpenThenClose)
    }

    @Test
    fun `un evenement juste apres un detournement est ignore`() {
        val action = decide(context(nowMs = 10_000L, lastTakeoverMs = 10_000L - RecentsTakeover.COOLDOWN_MS + 1))

        assertThat(action).isEqualTo(TakeoverAction.Ignore)
    }

    @Test
    fun `le detournement reprend une fois le delai passe`() {
        val action = decide(context(nowMs = 10_000L, lastTakeoverMs = 10_000L - RecentsTakeover.COOLDOWN_MS))

        assertThat(action).isInstanceOf(TakeoverAction.CloseThenOpen::class.java)
    }

    @Test
    fun `notre ecran deja ouvert se referme avec les Recents du systeme`() {
        assertThat(decide(context(ownScreenShowing = true))).isEqualTo(TakeoverAction.CloseAll)
    }

    @Test
    fun `l ecran deja ouvert ne se referme pas pendant le delai anti boucle`() {
        val action = decide(context(ownScreenShowing = true, nowMs = 10_000L, lastTakeoverMs = 9_800L))

        assertThat(action).isEqualTo(TakeoverAction.Ignore)
    }

    private fun watcher(settleMs: Long = RecentsTakeover.GESTURE_SETTLE_MS) =
        OverviewWatcher(startMs = 0L, settleMs = settleMs, startTimeoutMs = RecentsTakeover.START_TIMEOUT_MS)

    @Test
    fun `des Recents qui gardent le focus sont confirmes apres le delai`() {
        val watcher = watcher()

        assertThat(watcher.onSample(60, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(300, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(60 + RecentsTakeover.GESTURE_SETTLE_MS, present = true, focused = true))
            .isEqualTo(OverviewVerdict.CONFIRMED)
    }

    @Test
    fun `un balayage rapide vers l accueil n obtient jamais le focus et est abandonne`() {
        val watcher = watcher()

        assertThat(watcher.onSample(6, present = true, focused = false)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(63, present = true, focused = false)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(RecentsTakeover.START_TIMEOUT_MS, present = true, focused = false))
            .isEqualTo(OverviewVerdict.ABORT)
    }

    @Test
    fun `un geste qui finit a l accueil apres avoir eu le focus est abandonne`() {
        val watcher = watcher()

        assertThat(watcher.onSample(60, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(240, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(280, present = true, focused = false)).isEqualTo(OverviewVerdict.ABORT)
    }

    @Test
    fun `des Recents disparus sont abandonnes`() {
        assertThat(watcher().onSample(100, present = false, focused = false)).isEqualTo(OverviewVerdict.ABORT)
        assertThat(watcher().onSample(100, present = false, focused = true)).isEqualTo(OverviewVerdict.ABORT)
    }

    @Test
    fun `avec des boutons le premier focus suffit`() {
        val watcher = watcher(settleMs = RecentsTakeover.BUTTON_SETTLE_MS)

        assertThat(watcher.onSample(10, present = true, focused = false)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(50, present = true, focused = true)).isEqualTo(OverviewVerdict.CONFIRMED)
    }

    @Test
    fun `le delai de confirmation par gestes laisse passer un balayage rapide`() {
        // Un balayage vers l'accueil dure bien moins que le temps exigé pour des vrais Récents.
        assertThat(RecentsTakeover.GESTURE_SETTLE_MS).isAtLeast(300L)
        assertThat(RecentsTakeover.START_TIMEOUT_MS).isGreaterThan(RecentsTakeover.POLL_INTERVAL_MS * 4)
    }

    @Test
    fun `les delais proposes sont croissants et contiennent celui par defaut`() {
        val choices = RecentsTakeover.SETTLE_CHOICES_MS

        assertThat(choices).isInOrder()
        assertThat(choices).containsExactlyElementsIn(choices.distinct())
        assertThat(choices).contains(RecentsTakeover.GESTURE_SETTLE_MS.toInt())
    }

    @Test
    fun `un changement rapide d appli garde le focus aux Recents plus longtemps qu un balayage vers l accueil`() {
        // Mesuré sur émulateur (focus aux Récents / fin du geste) : accueil 250 ms -> 190 ms, appli précédente
        // 250 ms -> 590 ms. Le délai par défaut doit laisser le second cas se terminer avant la confirmation.
        val watcher = watcher()

        assertThat(watcher.onSample(60, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        assertThat(watcher.onSample(500, present = true, focused = true)).isEqualTo(OverviewVerdict.WAIT)
        // La cible du changement d'appli prend le focus : on abandonne avant d'avoir confirmé.
        assertThat(watcher.onSample(650, present = true, focused = false)).isEqualTo(OverviewVerdict.ABORT)
    }

    @Test
    fun `la strategie par defaut ouvre d abord`() {
        assertThat(TakeoverStrategy.DEFAULT).isEqualTo(TakeoverStrategy.OPEN_THEN_CLOSE)
    }

    @Test
    fun `une strategie inconnue retombe sur celle par defaut`() {
        assertThat(TakeoverStrategy.fromId(null)).isEqualTo(TakeoverStrategy.DEFAULT)
        assertThat(TakeoverStrategy.fromId("inconnue")).isEqualTo(TakeoverStrategy.DEFAULT)
        assertThat(TakeoverStrategy.fromId("open_then_close")).isEqualTo(TakeoverStrategy.OPEN_THEN_CLOSE)
    }
}
