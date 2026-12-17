package app.lawnchair.security

import android.app.PendingIntent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.util.Log
import androidx.annotation.WorkerThread
import app.lawnchair.allapps.hidden.appKeyOf
import java.lang.reflect.Field
import java.lang.reflect.Method

/**
 * Accès au verrouillage d'application natif d'Android (« App Lock », API 37.2 : `GET_APP_LOCK_INFO`,
 * `ApplicationInfo.isAppLockEnabled`, `PackageManager.getEnableAppLockIntentForPackage`).
 *
 * Le classpath de compilation du projet est celui d'Android 16 : ces API sont appelées **par réflexion**.
 * Elles exigent la permission `android.permission.LOCK_APPS` (accordée au rôle d'application d'accueil) et la
 * fonction peut être absente ou désactivée selon la version d'Android : la disponibilité est donc **sondée à
 * l'exécution** ([probe]) et jamais supposée.
 */
class NativeAppLock(private val context: Context) {

    /**
     * État du verrou natif à un instant donné.
     *
     * @property available le verrou natif répond et au moins une application peut être verrouillée
     * @property lockedKeys clés d'application (`paquet#idUtilisateur`) dont le verrou natif est actif
     */
    data class Snapshot(val available: Boolean, val lockedKeys: Set<String>) {
        companion object {
            val UNAVAILABLE = Snapshot(available = false, lockedKeys = emptySet())
        }
    }

    private val appLockInfoFlag: Long? = runCatching {
        PackageManager::class.java.getField("GET_APP_LOCK_INFO").getLong(null)
    }.getOrNull()

    private val enabledField: Field? = runCatching {
        ApplicationInfo::class.java.getField("isAppLockEnabled")
    }.getOrNull()

    private val supportedField: Field? = runCatching {
        ApplicationInfo::class.java.getField("isAppLockSupported")
    }.getOrNull()

    private val toggleIntentMethod: Method? = runCatching {
        PackageManager::class.java.getMethod(
            "getEnableAppLockIntentForPackage",
            String::class.java,
            java.lang.Boolean.TYPE,
        )
    }.getOrNull()

    /** `true` si cette version d'Android expose l'API (sans présumer qu'elle soit activée). */
    val isApiPresent: Boolean
        get() = appLockInfoFlag != null && enabledField != null && supportedField != null

    /**
     * Interroge le système : l'API est utilisable, la permission est accordée et au moins une application
     * peut être verrouillée. À appeler hors du thread principal.
     */
    @WorkerThread
    fun probe(): Snapshot {
        // Cette API n'existe que dans des versions d'Android très récentes ; la lecture de la liste d'applis, elle, exige l'API 33.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return Snapshot.UNAVAILABLE
        val flag = appLockInfoFlag ?: return Snapshot.UNAVAILABLE
        val enabled = enabledField ?: return Snapshot.UNAVAILABLE
        val supported = supportedField ?: return Snapshot.UNAVAILABLE
        if (context.checkSelfPermission(PERMISSION) != PackageManager.PERMISSION_GRANTED) {
            return Snapshot.UNAVAILABLE
        }
        return try {
            val userId = Process.myUserHandle().hashCode()
            val apps = context.packageManager.getInstalledApplications(PackageManager.ApplicationInfoFlags.of(flag))
            var anySupported = false
            val locked = HashSet<String>()
            for (info in apps) {
                if (supported.getBoolean(info)) anySupported = true
                if (enabled.getBoolean(info)) locked += appKeyOf(info.packageName, userId)
            }
            if (anySupported) Snapshot(available = true, lockedKeys = locked) else Snapshot.UNAVAILABLE
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to read the native app lock state", e)
            Snapshot.UNAVAILABLE
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Unable to read the native app lock state", e)
            Snapshot.UNAVAILABLE
        }
    }

    /**
     * `PendingIntent` du système qui active ou désactive le verrou natif de [packageName] (demande
     * d'authentification comprise), ou `null` si c'est impossible.
     */
    fun buildToggleIntent(packageName: String, enable: Boolean): PendingIntent? {
        val method = toggleIntentMethod ?: return null
        return try {
            method.invoke(context.packageManager, packageName, enable) as? PendingIntent
        } catch (e: ReflectiveOperationException) {
            Log.w(TAG, "Unable to build the native app lock intent for $packageName", e)
            null
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to build the native app lock intent for $packageName", e)
            null
        }
    }

    companion object {
        private const val TAG = "NativeAppLock"

        /** Permission réservée au rôle d'application d'accueil. */
        const val PERMISSION = "android.permission.LOCK_APPS"
    }
}
