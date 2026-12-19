package app.lawnchair.recents

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class RecentsLogicTest {

    private fun task(
        id: Int,
        pkg: String = "pkg.$id",
        cls: String? = "$pkg.Main",
        home: Boolean = false,
        user: Int = 0,
    ) = RecentTaskEntry(
        taskId = id,
        packageName = pkg,
        className = cls,
        userId = user,
        lastActiveTime = id.toLong(),
        isRunning = true,
        isHomeOrRecents = home,
    )

    @Test
    fun `les tâches de l'accueil et des Récents du système ne sont jamais affichées`() {
        val shown = RecentsLogic.visibleTasks(listOf(task(1), task(2, home = true), task(3)), emptySet())

        assertThat(shown.map { it.taskId }).containsExactly(1, 3).inOrder()
    }

    @Test
    fun `l'ordre du système est conservé et les doublons sont retirés`() {
        val shown = RecentsLogic.visibleTasks(listOf(task(5), task(2), task(5), task(9)), emptySet())

        assertThat(shown.map { it.taskId }).containsExactly(5, 2, 9).inOrder()
    }

    @Test
    fun `les écrans exclus par nom de classe sont retirés`() {
        val own = task(1, cls = "app.lawnchair.recents.ShizukuRecentsActivity")
        val system = task(2, cls = "com.android.quickstep.RecentsActivity")
        val app = task(3)

        val shown = RecentsLogic.visibleTasks(
            listOf(own, system, app),
            setOf("app.lawnchair.recents.ShizukuRecentsActivity", "com.android.quickstep.RecentsActivity"),
        )

        assertThat(shown).containsExactly(app)
    }

    @Test
    fun `une tâche sans classe connue reste affichée`() {
        val shown = RecentsLogic.visibleTasks(listOf(task(1, cls = null)), setOf("x.Y"))

        assertThat(shown.map { it.taskId }).containsExactly(1)
    }

    @Test
    fun `la liste est limitée au nombre demandé`() {
        val tasks = (1..10).map { task(it) }

        assertThat(RecentsLogic.visibleTasks(tasks, emptySet(), maxCount = 4).map { it.taskId })
            .containsExactly(1, 2, 3, 4).inOrder()
        assertThat(RecentsLogic.visibleTasks(tasks, emptySet(), maxCount = -3)).isEmpty()
    }

    @Test
    fun `Tout effacer épargne les tâches verrouillées`() {
        val tasks = listOf(task(1), task(2), task(3), task(4))

        val targets = RecentsLogic.clearAllTargets(tasks) { it.taskId == 2 || it.taskId == 4 }

        assertThat(targets.map { it.taskId }).containsExactly(1, 3).inOrder()
    }

    @Test
    fun `Tout effacer ferme tout quand rien n'est verrouillé`() {
        val tasks = listOf(task(1), task(2))

        assertThat(RecentsLogic.clearAllTargets(tasks) { false }).isEqualTo(tasks)
        assertThat(RecentsLogic.clearAllTargets(tasks) { true }).isEmpty()
    }

    @Test
    fun `les actions suivent l'ordre choisi et ne gardent que celles activées`() {
        val actions = RecentsLogic.orderedActions(
            "4,0,3,1,2",
            setOf(RecentAction.SHARE, RecentAction.SCREENSHOT, RecentAction.CLEAR_ALL),
        )

        assertThat(actions).containsExactly(
            RecentAction.CLEAR_ALL,
            RecentAction.SCREENSHOT,
            RecentAction.SHARE,
        ).inOrder()
    }

    @Test
    fun `un ordre illisible redonne l'ordre par défaut`() {
        val all = RecentAction.entries.toSet()

        assertThat(RecentsLogic.orderedActions("", all)).containsExactlyElementsIn(RecentAction.entries).inOrder()
        assertThat(RecentsLogic.orderedActions("abc,;;", all)).containsExactlyElementsIn(RecentAction.entries).inOrder()
        assertThat(RecentsLogic.orderedActions("42,-1", all)).containsExactlyElementsIn(RecentAction.entries).inOrder()
    }

    @Test
    fun `les identifiants d'action en double ou inconnus sont ignorés`() {
        val actions = RecentsLogic.orderedActions("1, 1 ,9,0", RecentAction.entries.toSet())

        assertThat(actions).containsExactly(RecentAction.SHARE, RecentAction.SCREENSHOT).inOrder()
    }

    @Test
    fun `une carte tirée assez loin vers le haut est fermée`() {
        assertThat(RecentsLogic.shouldDismiss(dragOffsetPx = -300f, flingVelocityPxPerSec = 0f, cardHeightPx = 1000f))
            .isTrue()
        assertThat(RecentsLogic.shouldDismiss(dragOffsetPx = -200f, flingVelocityPxPerSec = 0f, cardHeightPx = 1000f))
            .isFalse()
    }

    @Test
    fun `un geste vers le bas ou nul ne ferme jamais la carte`() {
        assertThat(RecentsLogic.shouldDismiss(0f, -5000f, 1000f)).isFalse()
        assertThat(RecentsLogic.shouldDismiss(120f, -5000f, 1000f)).isFalse()
        assertThat(RecentsLogic.shouldDismiss(-500f, 0f, 0f)).isFalse()
    }

    @Test
    fun `un balayage rapide après un court déplacement ferme la carte`() {
        assertThat(RecentsLogic.shouldDismiss(dragOffsetPx = -80f, flingVelocityPxPerSec = -2500f, cardHeightPx = 1000f))
            .isTrue()
        assertThat(RecentsLogic.shouldDismiss(dragOffsetPx = -80f, flingVelocityPxPerSec = -400f, cardHeightPx = 1000f))
            .isFalse()
    }

    @Test
    fun `un balayage rapide sans vrai déplacement ne ferme pas la carte`() {
        assertThat(RecentsLogic.shouldDismiss(dragOffsetPx = -10f, flingVelocityPxPerSec = -9000f, cardHeightPx = 1000f))
            .isFalse()
    }

    @Test
    fun `l'index du centre suit la fermeture d'une carte`() {
        // Fermer une carte avant celle du centre décale celle-ci d'un cran.
        assertThat(RecentsLogic.indexAfterRemoval(currentIndex = 3, removedIndex = 1, newSize = 5)).isEqualTo(2)
        // Fermer la carte du centre garde l'index : la suivante prend sa place.
        assertThat(RecentsLogic.indexAfterRemoval(currentIndex = 2, removedIndex = 2, newSize = 4)).isEqualTo(2)
        // Fermer la dernière carte ramène sur la nouvelle dernière.
        assertThat(RecentsLogic.indexAfterRemoval(currentIndex = 3, removedIndex = 3, newSize = 3)).isEqualTo(2)
        // Fermer une carte après celle du centre ne change rien.
        assertThat(RecentsLogic.indexAfterRemoval(currentIndex = 1, removedIndex = 4, newSize = 4)).isEqualTo(1)
        // Plus aucune carte : index 0.
        assertThat(RecentsLogic.indexAfterRemoval(currentIndex = 0, removedIndex = 0, newSize = 0)).isEqualTo(0)
    }
}
