package app.lawnchair.nexuslauncher

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class FeedGesturePolicyTest {

    private val density = 3f
    private val fastPx = FeedGesturePolicy.FLING_VELOCITY_DP * density * 2

    private fun shouldOpen(progress: Float, velocityPx: Float, rtl: Boolean = false, density: Float = this.density) =
        FeedGesturePolicy.shouldOpen(progress, velocityPx, rtl, density)

    @Test
    fun `sans tirage, rien ne s'ouvre même avec un geste rapide`() {
        assertThat(shouldOpen(progress = 0f, velocityPx = fastPx)).isFalse()
    }

    @Test
    fun `un tirage assez long ouvre le flux même sans vitesse`() {
        assertThat(shouldOpen(progress = FeedGesturePolicy.OPEN_PROGRESS, velocityPx = 0f)).isTrue()
    }

    @Test
    fun `un tirage court et lent referme le flux`() {
        assertThat(shouldOpen(progress = 0.1f, velocityPx = 100f)).isFalse()
    }

    @Test
    fun `un geste rapide vers le flux l'ouvre même après un tirage court`() {
        assertThat(shouldOpen(progress = 0.05f, velocityPx = fastPx)).isTrue()
    }

    @Test
    fun `un geste rapide en sens inverse annule même après un long tirage`() {
        assertThat(shouldOpen(progress = 0.8f, velocityPx = -fastPx)).isFalse()
    }

    @Test
    fun `de droite à gauche le sens du geste est inversé`() {
        assertThat(shouldOpen(progress = 0.05f, velocityPx = -fastPx, rtl = true)).isTrue()
        assertThat(shouldOpen(progress = 0.8f, velocityPx = fastPx, rtl = true)).isFalse()
    }

    @Test
    fun `le seuil de vitesse dépend de la densité de l'écran`() {
        val velocityPx = 1000f
        assertThat(shouldOpen(progress = 0.05f, velocityPx = velocityPx, density = 1f)).isTrue()
        assertThat(shouldOpen(progress = 0.05f, velocityPx = velocityPx, density = 3f)).isFalse()
    }
}
