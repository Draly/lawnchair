package app.lawnchair.recents

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.graphics.Bitmap
import android.graphics.drawable.Drawable
import android.os.UserHandle
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Une carte de l'écran Récents : la tâche et tout ce qu'il faut pour la dessiner. */
data class RecentCard(
    val entry: RecentTaskEntry,
    val component: ComponentName?,
    val label: String,
    val icon: Drawable?,
    val locked: Boolean,
) {
    val taskId: Int get() = entry.taskId
}

/** Résultat du chargement de la liste des tâches. */
sealed interface RecentsLoad {
    data class Ready(val cards: List<RecentCard>) : RecentsLoad

    /** Shizuku n'est pas utilisable : l'écran explique pourquoi et comment y remédier. */
    data class Unavailable(val shizuku: ShizukuState) : RecentsLoad

    /** Shizuku est prêt, mais le système a refusé ou ne propose pas l'appel attendu. */
    data class Failed(val reason: String) : RecentsLoad
}

/**
 * Source des tâches récentes pour l'écran Récents de Lawnchair : liste, miniatures, ouverture et
 * fermeture, le tout via Shizuku. Chaque appel système s'exécute hors du thread principal.
 */
class ShizukuTaskSource(context: Context) {
    private val appContext = context.applicationContext
    private val launcherApps = checkNotNull(appContext.getSystemService(LauncherApps::class.java))
    private val locks = RecentsLockStore(appContext)

    suspend fun loadCards(): RecentsLoad = withContext(Dispatchers.IO) {
        val state = ShizukuBridge.refresh()
        if (state != ShizukuState.READY) return@withContext RecentsLoad.Unavailable(state)
        val client = PrivilegedTaskClient.obtain().getOrElse {
            return@withContext RecentsLoad.Failed(describe(it))
        }
        try {
            val tasks = client.recentTasks(FETCH_COUNT)
            val byId = tasks.associateBy { it.entry.taskId }
            val visible = RecentsLogic.visibleTasks(tasks.map { it.entry }, excludedClassNames())
            RecentsLoad.Ready(visible.mapNotNull { entry -> byId[entry.taskId]?.let(::buildCard) })
        } catch (e: Throwable) {
            Log.w(TAG, "Lecture des tâches récentes impossible", e)
            RecentsLoad.Failed(describe(e))
        }
    }

    /** Dernier instantané connu (cache du système ou disque). */
    suspend fun cachedThumbnail(taskId: Int): Bitmap? = onClient { it.loadSnapshot(taskId) }

    /** Instantané tout frais : utile pour l'appli au premier plan, dont le cache est périmé. */
    suspend fun freshThumbnail(taskId: Int): Bitmap? = onClient { it.takeSnapshot(taskId) }

    /** Ramène la tâche au premier plan. */
    suspend fun launch(taskId: Int): Boolean = onClient { it.startFromRecents(taskId) } ?: false

    suspend fun close(taskId: Int): Boolean = onClient { it.removeTask(taskId) } ?: false

    /** Ferme les tâches données et retourne combien l'ont été. */
    suspend fun closeAll(taskIds: List<Int>): Int = onClient { client ->
        taskIds.count { id -> runCatching { client.removeTask(id) }.getOrDefault(false) }
    } ?: 0

    /**
     * Enregistre le verrou de la tâche. Retourne `false` si le système l'a refusé : un échec ici ne doit
     * jamais faire planter l'appli (sur Android 17, certains appels réservés au lanceur système sont refusés).
     */
    fun setLocked(card: RecentCard, locked: Boolean): Boolean {
        val component = card.component ?: return false
        return try {
            locks.setLocked(component, card.entry.userId, locked)
            true
        } catch (e: Throwable) {
            Log.w(TAG, "Verrouillage de la tâche impossible", e)
            false
        }
    }

    fun isLocked(entry: RecentTaskEntry, component: ComponentName?): Boolean = component?.let { locks.isLocked(it, entry.userId) } ?: false

    private suspend fun <T> onClient(block: (PrivilegedTaskClient) -> T?): T? = withContext(Dispatchers.IO) {
        val client = PrivilegedTaskClient.obtain().getOrNull() ?: return@withContext null
        try {
            block(client)
        } catch (e: Throwable) {
            Log.w(TAG, "Appel système refusé", e)
            null
        }
    }

    private fun excludedClassNames(): Set<String> = buildSet {
        add(ShizukuRecentsActivity::class.java.name)
        SystemRecents.component(appContext)?.let { add(it.className) }
    }

    private fun buildCard(task: SystemTask): RecentCard {
        val entry = task.entry
        val user = UserHandle.of(entry.userId)
        val activity = resolveActivity(task.component, entry.packageName, user)
        val label = activity?.label?.toString()
            ?: entry.label
            ?: entry.packageName
        val icon = runCatching { activity?.getBadgedIcon(0) }.getOrNull()
            ?: runCatching { appContext.packageManager.getApplicationIcon(entry.packageName) }.getOrNull()
        return RecentCard(entry, task.component, label, icon, isLocked(entry, task.component))
    }

    private fun resolveActivity(component: ComponentName?, packageName: String, user: UserHandle): LauncherActivityInfo? = runCatching {
        component?.let { launcherApps.resolveActivity(Intent().setComponent(it), user) }
            ?: launcherApps.getActivityList(packageName, user).firstOrNull()
    }.getOrNull()

    private fun describe(error: Throwable): String {
        val root = generateSequence(error) { it.cause }.last()
        return "${root.javaClass.simpleName}: ${root.message.orEmpty()}".trim()
    }

    private companion object {
        const val TAG = "ShizukuTaskSource"
        const val FETCH_COUNT = 40
    }
}
