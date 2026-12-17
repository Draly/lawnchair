package app.lawnchair.security

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle

/**
 * État « applis sécurisées » pour l'interface Compose : quelles applis sont sécurisées, quel mécanisme les
 * protège, et la commande pour en changer.
 */
@Stable
class SecuredAppsUi internal constructor(
    private val toggle: SecuredAppToggle,
    private val securedKeys: State<Set<String>>,
    private val nativeLock: State<Boolean>,
) {
    /** `true` si le verrouillage d'applis d'Android (et non le launcher) protège les applis sécurisées. */
    val isNativeLock: Boolean
        get() = nativeLock.value

    /** @param appKey clé d'application `paquet#idUtilisateur` */
    fun isSecured(appKey: String): Boolean = appKey in securedKeys.value

    /** Voir [SecuredAppToggle.request]. */
    fun request(appKey: String, packageName: String, label: CharSequence, secured: Boolean) {
        toggle.request(appKey, packageName, label, secured)
    }
}

/**
 * Observe les applis sécurisées et fournit la commande pour les modifier. L'état du verrou natif est relu à
 * chaque reprise de l'écran : l'utilisateur vient peut-être de le changer dans les réglages d'Android.
 */
@Composable
fun rememberSecuredAppsUi(): SecuredAppsUi {
    val context = LocalContext.current
    val provider = remember(context) { SecuredAppsProvider.INSTANCE.get(context) }
    val toggle = remember(context) { SecuredAppToggle(context) }
    DisposableEffect(toggle) {
        onDispose { toggle.cancel() }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        provider.refreshNative()
    }
    val securedKeys = provider.securedAppKeys.collectAsStateWithLifecycle(initialValue = provider.securedAppKeysCached())
    val nativeLock = provider.nativeAvailable.collectAsStateWithLifecycle(initialValue = provider.isNativeAvailable)
    return remember(toggle, securedKeys, nativeLock) { SecuredAppsUi(toggle, securedKeys, nativeLock) }
}
