package app.lawnchair.security

import android.content.Context
import android.os.Process
import android.os.UserHandle
import app.lawnchair.allapps.hidden.appKeyOf
import app.lawnchair.allapps.hidden.appKeyOfComponentKey
import app.lawnchair.allapps.hidden.appKeysOf
import app.lawnchair.preferences2.PreferenceManager2
import app.lawnchair.preferences2.firstCached
import app.lawnchair.util.MainThreadInitializedObject
import com.android.launcher3.util.Executors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Source de vérité des applications « sécurisées » (lancement soumis à l'authentification de
 * l'appareil : empreinte, visage ou code/schéma de verrouillage).
 *
 * Deux mécanismes, un seul actif à la fois :
 * - **verrou natif d'Android** quand il est disponible ([NativeAppLock]) : le système impose lui-même
 *   l'authentification, quel que soit le chemin de lancement. Les applications sécurisées sont alors celles
 *   dont le verrou natif est actif ;
 * - **drapeau interne** (préférence `secured_apps`) sinon : le launcher demande l'authentification avant
 *   chaque lancement qu'il effectue lui-même.
 *
 * Les clés sont des clés d'application `paquet#idUtilisateur` (voir `appKeyOfComponentKey`).
 */
class SecuredAppsProvider(context: Context) {

    private val prefs2 = PreferenceManager2.getInstance(context)
    private val nativeLock = NativeAppLock(context)
    private val nativeSnapshot = MutableStateFlow(NativeAppLock.Snapshot.UNAVAILABLE)

    private val internalKeys: Flow<Set<String>> =
        prefs2.securedApps.get().map { appKeysOf(it) }.distinctUntilChanged()

    /** Flux des applications sécurisées (natif si disponible, sinon drapeaux internes). */
    val securedAppKeys: Flow<Set<String>> = combine(internalKeys, nativeSnapshot) { internal, native ->
        if (native.available) native.lockedKeys else internal
    }.distinctUntilChanged()

    /** `true` si le verrou natif d'Android est disponible et prend en charge les applications sécurisées. */
    val isNativeAvailable: Boolean
        get() = nativeSnapshot.value.available

    /** Même information que [isNativeAvailable], sous forme de flux (pour l'interface). */
    val nativeAvailable: Flow<Boolean> = nativeSnapshot.map { it.available }.distinctUntilChanged()

    init {
        refreshNative()
    }

    /** Lecture instantanée (cache mémoire des préférences). Utilisable depuis n'importe quel thread. */
    fun securedAppKeysCached(): Set<String> {
        val native = nativeSnapshot.value
        return if (native.available) native.lockedKeys else internalKeysCached()
    }

    /** Applications marquées « sécurisées » dans le launcher (indépendamment du verrou natif). */
    fun internalKeysCached(): Set<String> = appKeysOf(prefs2.securedApps.firstCached(prefs2))

    /** `true` si l'application est sécurisée, par le verrou natif ou par le launcher. */
    fun isSecured(packageName: String, user: UserHandle?): Boolean = keyOf(packageName, user) in securedAppKeysCached()

    /**
     * `true` si c'est au launcher d'authentifier l'utilisateur avant de lancer cette application :
     * elle est marquée « sécurisée » et le verrou natif d'Android n'est pas là pour le faire.
     */
    fun needsLauncherAuth(packageName: String, user: UserHandle?): Boolean = !isNativeAvailable && keyOf(packageName, user) in internalKeysCached()

    /**
     * Interroge le verrou natif d'Android (disponibilité et applications verrouillées) en arrière-plan. À
     * appeler à la reprise du launcher : l'utilisateur a pu modifier le verrou dans les réglages système.
     */
    fun refreshNative() {
        if (!nativeLock.isApiPresent) return
        Executors.UI_HELPER_EXECUTOR.execute {
            nativeSnapshot.value = nativeLock.probe()
        }
    }

    /** `PendingIntent` du système qui active ou désactive le verrou natif de l'application, ou `null`. */
    fun buildNativeToggleIntent(packageName: String, enable: Boolean) = if (isNativeAvailable) nativeLock.buildToggleIntent(packageName, enable) else null

    /**
     * Marque ou démarque l'application dans le launcher. Retirer la protection doit avoir été autorisé par
     * l'appelant (voir [LaunchGatePolicy.forRemovingProtection]).
     *
     * @param appKey clé d'application `paquet#idUtilisateur`
     */
    suspend fun setInternalSecured(appKey: String, secured: Boolean) {
        // Les entrées déjà stockées peuvent être des clés de composants : on retire toutes celles de l'application.
        val updated = prefs2.securedApps.firstCached(prefs2).filterTo(HashSet()) { appKeyOfComponentKey(it) != appKey }
        if (secured) updated += appKey
        prefs2.securedApps.set(updated)
    }

    private fun keyOf(packageName: String, user: UserHandle?): String = appKeyOf(packageName, (user ?: Process.myUserHandle()).hashCode())

    companion object {
        @JvmField
        val INSTANCE = MainThreadInitializedObject(::SecuredAppsProvider)
    }
}
