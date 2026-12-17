package app.lawnchair.security

import android.app.KeyguardManager
import android.content.Context
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import androidx.annotation.RequiresApi

/**
 * Authentification de l'utilisateur par les moyens **natifs** d'Android : empreinte ou visage (classe forte),
 * sinon code, schéma ou mot de passe de verrouillage d'écran. Utilise le `BiometricPrompt` du framework :
 * aucune dépendance supplémentaire et aucun écran propre au launcher.
 *
 * Le `BiometricPrompt` à authentificateurs combinés exige Android 11 (API 30). Avant, l'authentification est
 * déclarée indisponible : une application sécurisée ne se lance alors pas, plutôt que de s'ouvrir sans protection.
 *
 * Une seule authentification à la fois.
 */
class DeviceAuthenticator(private val context: Context) {

    enum class Result {
        SUCCESS,

        /** L'utilisateur a refermé la boîte de dialogue, ou elle a été interrompue (retour à l'accueil…). */
        CANCELED,

        /** Erreur (capteur indisponible, trop d'essais…) : le système en a déjà informé l'utilisateur. */
        ERROR,
    }

    private var signal: CancellationSignal? = null

    /** `true` pendant qu'une boîte de dialogue d'authentification est affichée. */
    val isAuthenticating: Boolean
        get() = signal != null

    /** Capacité de l'appareil à authentifier maintenant. */
    fun availability(): AuthAvailability {
        val keyguard = context.getSystemService(KeyguardManager::class.java) ?: return AuthAvailability.UNAVAILABLE
        if (!keyguard.isDeviceSecure) return AuthAvailability.NO_SECURE_LOCK
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return AuthAvailability.UNAVAILABLE
        return strongOrCredentialAvailability()
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun strongOrCredentialAvailability(): AuthAvailability {
        val manager = context.getSystemService(BiometricManager::class.java) ?: return AuthAvailability.UNAVAILABLE
        return if (manager.canAuthenticate(authenticators()) == BiometricManager.BIOMETRIC_SUCCESS) {
            AuthAvailability.READY
        } else {
            AuthAvailability.UNAVAILABLE
        }
    }

    /**
     * Affiche la boîte de dialogue d'authentification du système. [onResult] est appelé une seule fois, sur le
     * thread principal. Retourne `false` (sans appeler [onResult]) si une authentification est déjà en cours
     * ou si la boîte de dialogue n'a pas pu être créée.
     */
    fun authenticate(title: CharSequence, subtitle: CharSequence?, onResult: (Result) -> Unit): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return showPrompt(title, subtitle, onResult)
    }

    @RequiresApi(Build.VERSION_CODES.R)
    private fun showPrompt(title: CharSequence, subtitle: CharSequence?, onResult: (Result) -> Unit): Boolean {
        if (signal != null) return false
        val prompt = try {
            BiometricPrompt.Builder(context)
                .setTitle(title)
                .apply { if (subtitle != null) setSubtitle(subtitle) }
                // Avec DEVICE_CREDENTIAL autorisé, le système fournit lui-même le repli : pas de bouton négatif.
                .setAllowedAuthenticators(authenticators())
                .setConfirmationRequired(false)
                .build()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to build the authentication prompt", e)
            return false
        }

        val cancellation = CancellationSignal()
        signal = cancellation
        var delivered = false
        val deliver = { result: Result ->
            if (!delivered) {
                delivered = true
                if (signal === cancellation) signal = null
                onResult(result)
            }
        }
        try {
            prompt.authenticate(
                cancellation,
                context.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult?) {
                        deliver(Result.SUCCESS)
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence?) {
                        deliver(
                            when (errorCode) {
                                BiometricPrompt.BIOMETRIC_ERROR_USER_CANCELED,
                                BiometricPrompt.BIOMETRIC_ERROR_CANCELED,
                                -> Result.CANCELED

                                else -> Result.ERROR
                            },
                        )
                    }
                },
            )
        } catch (e: RuntimeException) {
            Log.w(TAG, "Unable to show the authentication prompt", e)
            if (signal === cancellation) signal = null
            return false
        }
        return true
    }

    /** Interrompt l'authentification en cours, s'il y en a une (le résultat est alors [Result.CANCELED]). */
    fun cancel() {
        signal?.cancel()
    }

    /** Empreinte ou visage de classe forte, ou à défaut code, schéma ou mot de passe de l'écran de verrouillage. */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun authenticators(): Int = BiometricManager.Authenticators.BIOMETRIC_STRONG or
        BiometricManager.Authenticators.DEVICE_CREDENTIAL

    private companion object {
        const val TAG = "DeviceAuthenticator"
    }
}
