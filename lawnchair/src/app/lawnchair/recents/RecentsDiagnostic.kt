package app.lawnchair.recents

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.util.Log
import androidx.annotation.StringRes
import app.lawnchair.LawnchairApp
import com.android.launcher3.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Une ligne de l'écran de diagnostic. `ok` vaut `null` quand la ligne est purement informative. */
internal data class DiagnosticLine(val label: String, val value: String, val ok: Boolean?)

@StringRes
internal fun ShizukuState.descriptionRes(): Int = when (this) {
    ShizukuState.NOT_RUNNING -> R.string.shizuku_state_not_running
    ShizukuState.UNSUPPORTED -> R.string.shizuku_state_unsupported
    ShizukuState.PERMISSION_NEEDED -> R.string.shizuku_state_permission_needed
    ShizukuState.PERMISSION_DENIED -> R.string.shizuku_state_permission_denied
    ShizukuState.READY -> R.string.shizuku_state_ready
}

/**
 * Teste chaque maillon de la chaîne (Shizuku, appels système, miniatures, service d'accessibilité) et
 * dit précisément lequel ne répond pas. Sert à comprendre un échec sur un appareil donné.
 */
internal object RecentsDiagnostic {
    private const val TAG = "RecentsDiagnostic"

    suspend fun run(context: Context): List<DiagnosticLine> = withContext(Dispatchers.IO) {
        val lines = mutableListOf<DiagnosticLine>()

        fun add(@StringRes label: Int, value: String, ok: Boolean?) {
            val line = DiagnosticLine(context.getString(label), value, ok)
            Log.i(TAG, "${line.label} : ${line.value} (${line.ok})")
            lines += line
        }

        add(
            R.string.recents_diag_android,
            "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}) – ${Build.MODEL}",
            null,
        )

        val shizuku = ShizukuBridge.refresh()
        add(R.string.recents_diag_shizuku, context.getString(shizuku.descriptionRes()), shizuku == ShizukuState.READY)

        val system = SystemRecents.component(context)
        val providedByLawnchair = system?.packageName == context.packageName
        add(
            R.string.recents_diag_system_recents,
            when {
                system == null -> context.getString(R.string.recents_diag_none)
                providedByLawnchair -> "${system.packageName}/${system.className} (Lawnchair)"
                else -> "${system.packageName}/${system.className}"
            },
            null,
        )

        val bound = LawnchairApp.instance.isAccessibilityServiceBound()
        add(
            R.string.recents_diag_accessibility,
            context.getString(if (bound) R.string.recents_diag_connected else R.string.recents_diag_not_connected),
            bound,
        )

        val client = PrivilegedTaskClient.obtain()
        add(
            R.string.recents_diag_calls,
            client.fold(
                onSuccess = { c -> c.capabilities().entries.joinToString("\n") { (name, ok) -> "${if (ok) "✓" else "✗"} $name" } },
                onFailure = ::describe,
            ),
            client.isSuccess,
        )
        val privileged = client.getOrNull() ?: return@withContext lines

        val tasks = runCatching { privileged.recentTasks(RecentsLogic.MAX_TASKS) }
        val visible = tasks.getOrNull()?.let { all ->
            RecentsLogic.visibleTasks(all.map { it.entry }, emptySet(), RecentsLogic.MAX_TASKS)
        }
        add(
            R.string.recents_diag_tasks,
            tasks.fold(
                onSuccess = { all -> context.getString(R.string.recents_diag_tasks_value, all.size, visible?.size ?: 0) },
                onFailure = ::describe,
            ),
            tasks.isSuccess,
        )
        val first = visible?.firstOrNull() ?: return@withContext lines

        add(R.string.recents_diag_snapshot_cached, describeSnapshot(context) { privileged.loadSnapshot(first.taskId) }, null)
        add(R.string.recents_diag_snapshot_fresh, describeSnapshot(context) { privileged.takeSnapshot(first.taskId) }, null)
        lines
    }

    private fun describeSnapshot(context: Context, load: () -> Bitmap?): String = try {
        load()?.let { "${it.width}×${it.height}" } ?: context.getString(R.string.recents_diag_none)
    } catch (e: Throwable) {
        describe(e)
    }

    private fun describe(error: Throwable): String = "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
}
