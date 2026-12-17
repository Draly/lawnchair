package app.lawnchair.security

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class LaunchGatePolicyTest {

    @Test
    fun `une application non protégée par le launcher se lance sans condition`() {
        for (availability in AuthAvailability.entries) {
            assertThat(LaunchGatePolicy.forLaunch(needsLauncherAuth = false, availability = availability))
                .isEqualTo(GateDecision.ALLOW)
        }
    }

    @Test
    fun `une authentification possible est demandée avant le lancement`() {
        assertThat(LaunchGatePolicy.forLaunch(needsLauncherAuth = true, availability = AuthAvailability.READY))
            .isEqualTo(GateDecision.AUTHENTICATE)
    }

    @Test
    fun `sans verrouillage d'écran, l'application se lance avec un avertissement`() {
        assertThat(LaunchGatePolicy.forLaunch(needsLauncherAuth = true, availability = AuthAvailability.NO_SECURE_LOCK))
            .isEqualTo(GateDecision.ALLOW_UNPROTECTED)
    }

    @Test
    fun `une authentification impossible bloque le lancement`() {
        assertThat(LaunchGatePolicy.forLaunch(needsLauncherAuth = true, availability = AuthAvailability.UNAVAILABLE))
            .isEqualTo(GateDecision.DENY)
    }

    @Test
    fun `retirer la protection exige la même authentification que le lancement`() {
        for (availability in AuthAvailability.entries) {
            assertThat(LaunchGatePolicy.forRemovingProtection(availability))
                .isEqualTo(LaunchGatePolicy.forLaunch(needsLauncherAuth = true, availability = availability))
        }
    }
}
