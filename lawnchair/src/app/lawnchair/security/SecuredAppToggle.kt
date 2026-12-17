package app.lawnchair.security

import android.app.PendingIntent
import android.content.Context
import android.util.Log
import android.widget.Toast
import com.android.launcher3.R
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

/**
 * Applique la demande de l'utilisateur « sécuriser » ou « ne plus sécuriser » une application depuis
 * l'interface (boîte de personnalisation d'une appli, liste des applis masquées).
 *
 * - **Verrou natif d'Android disponible** : le système porte lui-même l'authentification ; on lui transmet la
 *   demande (`PendingIntent`) et l'état est relu quand l'utilisateur revient ([SecuredAppsProvider.refreshNative]).
 * - **Sinon (drapeau du launcher)** : ajouter la protection est libre ; la **retirer** exige de s'authentifier,
 *   sans quoi quiconque tient le téléphone déverrouillé pourrait la lever. S'il n'y a aucun verrouillage d'écran,
 *   la protection n'a de toute façon aucun effet et le retrait est libre.
 */
class SecuredAppToggle(private val context: Context) {

    private val provider = SecuredAppsProvider.INSTANCE.get(context)
    private val authenticator = DeviceAuthenticator(context)

    // Vit aussi longtemps que cet objet : l'écriture de la préférence suit l'authentification, même si la boîte de
    // dialogue qui l'a demandée est refermée entre-temps.
    private val scope = MainScope()

    /**
     * @param appKey clé d'application `paquet#idUtilisateur`
     * @param secured état demandé
     */
    fun request(appKey: String, packageName: String, label: CharSequence, secured: Boolean) {
        if (provider.isNativeAvailable) {
            requestNative(packageName, secured)
            return
        }
        if (secured) {
            setInternal(appKey, true)
            return
        }
        when (LaunchGatePolicy.forRemovingProtection(authenticator.availability())) {
            GateDecision.AUTHENTICATE -> authenticateThenRemove(appKey, label)
            GateDecision.ALLOW, GateDecision.ALLOW_UNPROTECTED -> setInternal(appKey, false)
            GateDecision.DENY -> toast(R.string.secured_apps_auth_unavailable)
        }
    }

    /** Interrompt l'authentification en cours (l'écran qui l'avait demandée disparaît). */
    fun cancel() {
        authenticator.cancel()
    }

    private fun authenticateThenRemove(appKey: String, label: CharSequence) {
        val started = authenticator.authenticate(
            title = context.getString(R.string.secured_app_remove_title),
            subtitle = context.getString(R.string.secured_app_remove_subtitle, label),
        ) { result ->
            if (result == DeviceAuthenticator.Result.SUCCESS) setInternal(appKey, false)
        }
        // `false` aussi quand une boîte de dialogue est déjà affichée : dans ce cas, il n'y a rien à signaler.
        if (!started && !authenticator.isAuthenticating) toast(R.string.secured_apps_auth_unavailable)
    }

    private fun requestNative(packageName: String, secured: Boolean) {
        val intent = provider.buildNativeToggleIntent(packageName, secured)
        if (intent == null) {
            toast(R.string.secured_apps_native_failed)
            return
        }
        try {
            intent.send()
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "The native app lock request was canceled for $packageName", e)
            toast(R.string.secured_apps_native_failed)
        }
    }

    private fun setInternal(appKey: String, secured: Boolean) {
        scope.launch { provider.setInternalSecured(appKey, secured) }
    }

    private fun toast(messageRes: Int) {
        Toast.makeText(context, messageRes, Toast.LENGTH_SHORT).show()
    }

    private companion object {
        const val TAG = "SecuredAppToggle"
    }
}
