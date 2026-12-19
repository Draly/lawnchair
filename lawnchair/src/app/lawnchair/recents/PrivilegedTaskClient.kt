package app.lawnchair.recents

import android.app.ActivityManager
import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.hardware.HardwareBuffer
import android.os.Bundle
import android.os.IBinder
import android.os.IInterface
import android.os.Process
import android.util.Log
import java.lang.reflect.Field
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

/** Une tâche renvoyée par le système, avec ce qu'il faut pour l'afficher et la piloter. */
internal class SystemTask(
    val entry: RecentTaskEntry,
    /** Composant de lancement de la tâche : sert à l'icône, au libellé et au verrouillage. */
    val component: ComponentName?,
    /** Type d'activité du système (1 standard, 2 accueil, 3 Récents), 0 si inconnu. */
    val activityType: Int = 0,
    /** La tâche est affichée à l'écran (champ `isVisible` du système), `null` s'il n'est pas fourni. */
    val isVisible: Boolean? = null,
    /** La tâche a le focus (champ `isFocused` du système), `null` s'il n'est pas fourni. */
    val isFocused: Boolean? = null,
) {
    /** Résumé court pour les journaux de diagnostic. */
    fun describe(): String {
        val name = component?.className?.substringAfterLast('.') ?: entry.packageName
        return "#${entry.taskId} t$activityType $name v=${flag(isVisible)} f=${flag(isFocused)}"
    }

    private fun flag(value: Boolean?) = when (value) {
        true -> "1"
        false -> "0"
        null -> "?"
    }
}

/** État des Récents du système à un instant donné. */
internal data class RecentsState(
    /** La tâche des Récents du système existe. */
    val present: Boolean,
    /** Elle est la tâche qui a le focus (donc réellement affichée, pas seulement en cours de création). */
    val focused: Boolean,
)

/**
 * Appels au gestionnaire de tâches du système (`IActivityTaskManager`) exécutés avec l'identité de
 * Shizuku. Tout passe par la réflexion : les signatures changent d'une version d'Android à l'autre
 * (les instantanés ont migré vers `ITaskSnapshotManager` sous Android 17), et chaque appel
 * absent est signalé proprement plutôt que de faire planter le lanceur.
 */
internal class PrivilegedTaskClient private constructor(
    private val atm: Any,
    private val atmInterface: Class<*>,
    val generation: Int,
) {
    private val getRecentTasks = atmInterface.findMethod(
        "getRecentTasks",
        Int::class.java,
        Int::class.java,
        Int::class.java,
    )
    private val startActivityFromRecents = atmInterface.findMethod(
        "startActivityFromRecents",
        Int::class.java,
        Bundle::class.java,
    )
    private val removeTaskMethod = atmInterface.findMethod("removeTask", Int::class.java)
    private val legacyGetSnapshot = atmInterface.findMethod(
        "getTaskSnapshot",
        Int::class.java,
        Boolean::class.java,
    )
    private val legacyTakeSnapshot = atmInterface.findMethod(
        "takeTaskSnapshot",
        Int::class.java,
        Boolean::class.java,
    )
    private val getSnapshotManager = atmInterface.findMethod("getTaskSnapshotManager")

    /** La signature de `getTasks` varie selon la version d'Android : on retient la plus complète. */
    private val getTasksMethod = atmInterface.methods
        .filter { it.name == "getTasks" }
        .maxByOrNull { it.parameterTypes.size }

    /** Idem pour `startActivityAsUser`, dont les paramètres ont changé selon les versions. */
    private val startActivityAsUserMethod = atmInterface.methods
        .filter { it.name == "startActivityAsUser" }
        .maxByOrNull { it.parameterTypes.size }

    /** Service d'instantanés d'Android 17 et plus, ou `null` sur les versions antérieures. */
    private val snapshotService: SnapshotService? by lazy {
        try {
            createSnapshotService()
        } catch (e: Throwable) {
            Log.w(TAG, "Service d'instantanés indisponible", e)
            null
        }
    }

    private class SnapshotService(val service: Any, val getSnapshot: Method, val takeSnapshot: Method)

    /** Noms des appels disponibles, pour l'écran de diagnostic. */
    fun capabilities(): Map<String, Boolean> = mapOf(
        "getRecentTasks" to (getRecentTasks != null),
        "startActivityFromRecents" to (startActivityFromRecents != null),
        "removeTask" to (removeTaskMethod != null),
        "getTasks" to (getTasksMethod != null),
        "instantanés (ITaskSnapshotManager)" to (getSnapshotManager != null),
        "instantanés (IActivityTaskManager)" to (legacyGetSnapshot != null && legacyTakeSnapshot != null),
    )

    fun recentTasks(maxNum: Int): List<SystemTask> {
        val method = requireNotNull(getRecentTasks) { "IActivityTaskManager.getRecentTasks est absent" }
        val userId = Process.myUid() / PER_USER_RANGE
        val slice = method.call(atm, maxNum, RECENT_IGNORE_UNAVAILABLE or RECENT_INCLUDE_PROFILES, userId)
            ?: return emptyList()
        val list = slice.javaClass.getMethod("getList").invoke(slice) as? List<*> ?: return emptyList()
        return list.mapNotNull(TaskInfoReader::read)
    }

    /** Dernier instantané connu de la tâche (cache du système ou disque), ou `null`. */
    fun loadSnapshot(taskId: Int): Bitmap? {
        val raw = snapshotService?.let { it.getSnapshot.call(it.service, taskId, NO_CAPTURE_TIME, RESOLUTION_ANY) }
            ?: legacyGetSnapshot?.let { it.call(atm, taskId, false) ?: it.call(atm, taskId, true) }
        return raw?.let(::snapshotToBitmap)
    }

    /** Demande un instantané tout frais (la tâche au premier plan n'en a pas de récent en cache). */
    fun takeSnapshot(taskId: Int): Bitmap? {
        val raw = snapshotService?.let { it.takeSnapshot.call(it.service, taskId, true, false, false) }
            ?: legacyTakeSnapshot?.call(atm, taskId, true)
        return raw?.let(::snapshotToBitmap)
    }

    /** Ramène la tâche au premier plan, comme un appui sur sa carte dans les Récents. */
    fun startFromRecents(taskId: Int, options: Bundle? = null): Boolean {
        val method = requireNotNull(startActivityFromRecents) { "startActivityFromRecents est absent" }
        val result = method.call(atm, taskId, options) as? Int ?: return false
        return result in START_SUCCESS_RANGE
    }

    fun removeTask(taskId: Int): Boolean {
        val method = requireNotNull(removeTaskMethod) { "removeTask est absent" }
        return method.call(atm, taskId) as? Boolean ?: false
    }

    /**
     * Lance une activité avec l'identité du shell. Certaines activités exigent une permission que seuls le
     * shell et le système détiennent : le flux de l'app Google demande `SYSTEM_APPLICATION_OVERLAY`. Les
     * arguments sont remplis d'après leur type pour absorber les changements de signature.
     */
    fun startActivity(intent: Intent, options: Bundle? = null): Boolean {
        val method = requireNotNull(startActivityAsUserMethod) { "startActivityAsUser est absent" }
        val userId = Process.myUid() / PER_USER_RANGE
        val intCount = method.parameterTypes.count { it == Int::class.java }
        var intIndex = 0
        var stringIndex = 0
        val args: Array<Any?> = method.parameterTypes.map<Class<*>, Any?> { type ->
            when (type) {
                Intent::class.java -> intent

                Bundle::class.java -> options

                // Le premier texte est le paquet appelant, qui doit appartenir à l'identité shell.
                String::class.java -> if (stringIndex++ == 0) SHELL_PACKAGE else null

                // Les entiers sont le code de requête et les drapeaux, puis l'utilisateur en dernier.
                Int::class.java -> if (++intIndex == intCount) userId else 0

                // Le thread appelant, le jeton de résultat et le profileur restent vides.
                else -> null
            }
        }.toTypedArray()
        val result = method.call(atm, *args) as? Int ?: return false
        return result in START_SUCCESS_RANGE
    }

    /** Tâches en cours d'exécution, y compris celles du lanceur : les Récents du système en font partie. */
    fun runningTasks(maxNum: Int = RUNNING_TASKS_MAX): List<SystemTask> {
        val method = requireNotNull(getTasksMethod) { "IActivityTaskManager.getTasks est absent" }
        var intIndex = 0
        val args: Array<Any?> = method.parameterTypes.map<Class<*>, Any?> { type ->
            when (type) {
                // Le premier entier est le nombre maximal de tâches, le suivant l'écran (principal).
                Int::class.java -> if (intIndex++ == 0) maxNum else DEFAULT_DISPLAY_ID

                Boolean::class.java -> false

                else -> null
            }
        }.toTypedArray()
        val list = method.call(atm, *args) as? List<*> ?: return emptyList()
        return list.mapNotNull(TaskInfoReader::read)
    }

    /**
     * Ferme la tâche des Récents du système (l'activité `RecentsActivity` du lanceur Pixel). C'est l'effet
     * d'un « retour » depuis ces Récents, sans envoyer de touche à l'appli qui a le focus.
     * Retourne le nombre de tâches fermées.
     */
    fun closeSystemRecents(recents: ComponentId): Int = runningTasks()
        .filter { it.matches(recents) }
        .count { removeTask(it.entry.taskId) }

    /**
     * Où en sont les Récents du système : la tâche existe-t-elle, et a-t-elle le focus ? Le focus est lu dans
     * le champ `isFocused` quand le système le fournit ; sinon la tâche en tête de liste (la plus récente) le porte.
     */
    fun systemRecentsState(recents: ComponentId): RecentsState {
        val tasks = runningTasks(STATE_TASKS_MAX)
        val task = tasks.firstOrNull { it.matches(recents) }
        val focusedTask = tasks.firstOrNull { it.isFocused == true } ?: tasks.firstOrNull()
        return RecentsState(present = task != null, focused = task != null && task === focusedTask)
    }

    /**
     * `true` quand la tâche qui a le focus est une appli ordinaire d'un autre paquet que `ownPackage` : ni
     * l'accueil, ni les Récents, ni nous. C'est ce qu'on voit quand notre écran a été repoussé derrière l'appli.
     */
    fun foregroundIsApp(ownPackage: String): Boolean {
        val tasks = runningTasks(STATE_TASKS_MAX)
        val top = tasks.firstOrNull { it.isFocused == true } ?: tasks.firstOrNull() ?: return false
        return !top.entry.isHomeOrRecents && top.entry.packageName != ownPackage
    }

    private fun SystemTask.matches(recents: ComponentId): Boolean {
        val component = component ?: return false
        return component.packageName == recents.packageName && component.className == recents.className
    }

    private fun createSnapshotService(): SnapshotService? {
        val getter = getSnapshotManager ?: return null
        val raw = getter.call(atm) ?: return null
        val serviceInterface = Class.forName("android.window.ITaskSnapshotManager")
        // Le système rend un binder : on le fait aussi passer par Shizuku pour garder l'identité shell.
        val binder = (raw as? IInterface)?.asBinder()
        val service = if (binder != null) {
            Class.forName("android.window.ITaskSnapshotManager\$Stub")
                .getMethod("asInterface", IBinder::class.java)
                .invoke(null, ShizukuBridge.privileged(binder)) ?: raw
        } else {
            raw
        }
        val get = serviceInterface.findMethod(
            "getTaskSnapshot",
            Int::class.java,
            Long::class.java,
            Int::class.java,
        ) ?: return null
        val take = serviceInterface.findMethod(
            "takeTaskSnapshot",
            Int::class.java,
            Boolean::class.java,
            Boolean::class.java,
            Boolean::class.java,
        ) ?: return null
        return SnapshotService(service, get, take)
    }

    private fun snapshotToBitmap(snapshot: Any): Bitmap? {
        val type = snapshot.javaClass
        val wrap = type.findMethod("wrapToBitmap")
        if (wrap != null) {
            // Android 17 : le tampon matériel ne s'obtient plus que par wrapToBitmap().
            val bitmap = wrap.call(snapshot) as? Bitmap
            type.findMethod("closeBuffer")?.let { close -> runCatching { close.call(snapshot) } }
            if (bitmap != null) return bitmap
        }
        val buffer = type.findMethod("getHardwareBuffer")?.call(snapshot) as? HardwareBuffer ?: return null
        val colorSpace = type.findMethod("getColorSpace")?.call(snapshot) as? ColorSpace
        return Bitmap.wrapHardwareBuffer(buffer, colorSpace)
    }

    companion object {
        private const val TAG = "PrivilegedTaskClient"
        private const val ATM_SERVICE = "activity_task"
        private const val SHELL_PACKAGE = "com.android.shell"
        private const val RECENT_IGNORE_UNAVAILABLE = 0x0002
        private const val RECENT_INCLUDE_PROFILES = 0x0004
        private const val RESOLUTION_ANY = 3
        private const val NO_CAPTURE_TIME = -1L
        private const val PER_USER_RANGE = 100_000
        private const val RUNNING_TASKS_MAX = 50
        private const val STATE_TASKS_MAX = 8
        private const val DEFAULT_DISPLAY_ID = 0
        private val START_SUCCESS_RANGE = 0..99

        @Volatile
        private var cached: PrivilegedTaskClient? = null

        /** Client prêt à l'emploi, ou la raison pour laquelle il ne l'est pas. */
        @Synchronized
        fun obtain(): Result<PrivilegedTaskClient> {
            val generation = ShizukuBridge.generation
            cached?.takeIf { it.generation == generation }?.let { return Result.success(it) }
            return runCatching {
                check(ShizukuBridge.isReady) { "Shizuku n'est pas prêt (service arrêté ou autorisation manquante)" }
                val binder = checkNotNull(ShizukuBridge.systemBinder(ATM_SERVICE)) { "Service activity_task introuvable" }
                val atmInterface = Class.forName("android.app.IActivityTaskManager")
                val atm = checkNotNull(
                    Class.forName("android.app.IActivityTaskManager\$Stub")
                        .getMethod("asInterface", IBinder::class.java)
                        .invoke(null, ShizukuBridge.privileged(binder)),
                ) { "IActivityTaskManager.Stub.asInterface a renvoyé null" }
                PrivilegedTaskClient(atm, atmInterface, generation)
            }.onSuccess { cached = it }
                .onFailure { Log.w(TAG, "Client privilégié indisponible", it) }
        }
    }
}

internal fun Class<*>.findMethod(name: String, vararg parameterTypes: Class<*>): Method? = try {
    getMethod(name, *parameterTypes)
} catch (_: NoSuchMethodException) {
    null
}

/** Appelle la méthode en remontant la vraie exception (SecurityException, RemoteException…). */
internal fun Method.call(target: Any?, vararg args: Any?): Any? = try {
    invoke(target, *args)
} catch (e: InvocationTargetException) {
    throw e.targetException ?: e
}

/** Lecture, par réflexion, des champs publics de `ActivityManager.RecentTaskInfo` (classe masquée côté SDK). */
internal object TaskInfoReader {
    private const val ACTIVITY_TYPE_HOME = 2
    private const val ACTIVITY_TYPE_RECENTS = 3

    private val fields = HashMap<String, Field?>()

    fun read(info: Any?): SystemTask? {
        if (info == null) return null
        val taskId = int(info, "taskId") ?: return null
        if (taskId < 0) return null
        val baseIntent = field(info, "baseIntent") as? Intent
        val component = listOf(
            baseIntent?.component,
            field(info, "realActivity") as? ComponentName,
            field(info, "origActivity") as? ComponentName,
            field(info, "baseActivity") as? ComponentName,
            field(info, "topActivity") as? ComponentName,
        ).firstOrNull { it != null }
        val packageName = component?.packageName ?: baseIntent?.`package` ?: return null
        val activityType = activityType(info)
        val isHome = baseIntent?.categories?.contains(Intent.CATEGORY_HOME) == true ||
            activityType == ACTIVITY_TYPE_HOME || activityType == ACTIVITY_TYPE_RECENTS
        val description = field(info, "taskDescription") as? ActivityManager.TaskDescription
        val entry = RecentTaskEntry(
            taskId = taskId,
            packageName = packageName,
            className = component?.className,
            userId = int(info, "userId") ?: 0,
            lastActiveTime = long(info, "lastActiveTime") ?: 0L,
            isRunning = (field(info, "isRunning") as? Boolean) ?: true,
            isHomeOrRecents = isHome,
            label = description?.label,
            backgroundColor = description?.let { runCatching { it.backgroundColor }.getOrNull() }?.takeIf { it != 0 },
        )
        return SystemTask(
            entry = entry,
            component = component,
            activityType = activityType,
            isVisible = field(info, "isVisible") as? Boolean,
            isFocused = field(info, "isFocused") as? Boolean,
        )
    }

    private fun activityType(info: Any): Int = try {
        val configuration = field(info, "configuration") as? Configuration
        val windowConfiguration = configuration?.let { Configuration::class.java.getField("windowConfiguration").get(it) }
        windowConfiguration?.let { it.javaClass.getMethod("getActivityType").invoke(it) as? Int } ?: 0
    } catch (_: ReflectiveOperationException) {
        0
    }

    private fun field(info: Any, name: String): Any? = try {
        fieldFor(info, name)?.get(info)
    } catch (_: ReflectiveOperationException) {
        null
    }

    private fun int(info: Any, name: String): Int? = field(info, name) as? Int

    private fun long(info: Any, name: String): Long? = field(info, name) as? Long

    @Synchronized
    private fun fieldFor(info: Any, name: String): Field? = fields.getOrPut(name) {
        try {
            info.javaClass.getField(name)
        } catch (_: NoSuchFieldException) {
            null
        }
    }
}
