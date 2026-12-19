package app.lawnchair.recents

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper

/** Disponibilité de Shizuku vue depuis le lanceur (aucun accès root n'est nécessaire). */
enum class ShizukuState {
    /** Le service Shizuku ne tourne pas (ou son binder n'a pas encore été reçu). */
    NOT_RUNNING,

    /** Version de Shizuku trop ancienne pour l'API utilisée. */
    UNSUPPORTED,

    /** Shizuku tourne, mais l'autorisation n'a pas encore été demandée à l'utilisateur. */
    PERMISSION_NEEDED,

    /** L'utilisateur a refusé définitivement : l'autorisation se donne depuis l'application Shizuku. */
    PERMISSION_DENIED,

    /** Prêt : les appels privilégiés sont possibles. */
    READY,
}

/**
 * Pont vers le service Shizuku : état, demande d'autorisation et enveloppe de binder.
 *
 * Shizuku fait exécuter nos appels système avec l'identité « shell », qui détient les permissions
 * dont l'écran Récents a besoin (liste des tâches, instantanés, ouverture et fermeture de tâches).
 */
object ShizukuBridge {
    private const val TAG = "ShizukuBridge"
    private const val PERMISSION_REQUEST_CODE = 0x5A17

    const val MANAGER_PACKAGE = "moe.shizuku.privileged.api"

    private val mutableState = MutableStateFlow(ShizukuState.NOT_RUNNING)

    /** État courant, mis à jour dès que Shizuku démarre, s'arrête ou que l'autorisation change. */
    val state: StateFlow<ShizukuState> = mutableState.asStateFlow()

    /** Incrémenté à chaque (re)connexion ou perte du service : invalide les clients mis en cache. */
    @Volatile
    var generation: Int = 0
        private set

    private var listening = false

    private val onBinderReceived = Shizuku.OnBinderReceivedListener {
        generation++
        refresh()
    }
    private val onBinderDead = Shizuku.OnBinderDeadListener {
        generation++
        refresh()
    }
    private val onPermissionResult = Shizuku.OnRequestPermissionResultListener { _, _ -> refresh() }

    /** Commence à suivre l'état de Shizuku. Sans effet si c'est déjà fait. */
    @Synchronized
    fun start() {
        if (!listening) {
            listening = true
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(onBinderReceived)
                Shizuku.addBinderDeadListener(onBinderDead)
                Shizuku.addRequestPermissionResultListener(onPermissionResult)
            }.onFailure { Log.w(TAG, "Écoute de Shizuku impossible", it) }
        }
        refresh()
    }

    /** Relit l'état réel (l'autorisation peut être retirée depuis l'application Shizuku). */
    fun refresh(): ShizukuState {
        val value = computeState()
        mutableState.value = value
        return value
    }

    val isReady: Boolean get() = refresh() == ShizukuState.READY

    private fun computeState(): ShizukuState = try {
        when {
            !Shizuku.pingBinder() -> ShizukuState.NOT_RUNNING
            Shizuku.isPreV11() -> ShizukuState.UNSUPPORTED
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> ShizukuState.READY
            Shizuku.shouldShowRequestPermissionRationale() -> ShizukuState.PERMISSION_DENIED
            else -> ShizukuState.PERMISSION_NEEDED
        }
    } catch (e: Throwable) {
        Log.w(TAG, "État de Shizuku indisponible", e)
        ShizukuState.NOT_RUNNING
    }

    /** Affiche la demande d'autorisation de Shizuku. Retourne `false` si elle n'est pas possible. */
    fun requestPermission(): Boolean = try {
        if (refresh() == ShizukuState.PERMISSION_NEEDED) {
            Shizuku.requestPermission(PERMISSION_REQUEST_CODE)
            true
        } else {
            false
        }
    } catch (e: Throwable) {
        Log.w(TAG, "Demande d'autorisation Shizuku impossible", e)
        false
    }

    fun isManagerInstalled(context: Context): Boolean = managerLaunchIntent(context) != null

    /** Ouvre l'application Shizuku (pour la démarrer ou accorder l'autorisation). */
    fun openManager(context: Context): Boolean {
        val intent = managerLaunchIntent(context) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }

    private fun managerLaunchIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(MANAGER_PACKAGE)

    /** Binder d'un service système, tel que le voit le processus du lanceur. */
    internal fun systemBinder(name: String): IBinder? = SystemServiceHelper.getSystemService(name)

    /** Enveloppe un binder : ses transactions s'exécutent dans le service Shizuku (identité shell). */
    internal fun privileged(binder: IBinder): IBinder = ShizukuBinderWrapper(binder)
}
