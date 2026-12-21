package app.lawnchair.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DockCellSizeTest {

    // Valeurs relevées sur le Pixel 9 Pro : icône de 195 px, texte de 52 px, 13 px entre l'icône et le texte,
    // et 48 dp = 144 px de zone tactile minimale.
    private val icon = 195
    private val label = 52
    private val gap = 13
    private val minTouch = 144

    private fun full(showLabels: Boolean) = DockCellSize.calculate(icon, label, showLabels, minTouch)

    private fun compact(showLabels: Boolean) = DockCellSize.calculateCompact(icon, label, gap, showLabels, minTouch)

    private fun withFactor(factor: Float, showLabels: Boolean = false, iconSize: Int = icon) =
        DockCellSize.calculate(iconSize, label, gap, showLabels, minTouch, factor)

    @Test
    fun `la cellule complète d'une icône de 195 px mesure 342 px`() {
        assertThat(full(showLabels = false)).isEqualTo(342)
    }

    @Test
    fun `la cellule compacte sans étiquette mesure 220 px`() {
        assertThat(compact(showLabels = false)).isEqualTo(220)
    }

    @Test
    fun `le facteur 1 redonne exactement la cellule complète`() {
        assertThat(withFactor(1f, showLabels = false)).isEqualTo(full(showLabels = false))
        assertThat(withFactor(1f, showLabels = true)).isEqualTo(full(showLabels = true))
    }

    @Test
    fun `le facteur 0 donne la cellule compacte`() {
        assertThat(withFactor(0f, showLabels = false)).isEqualTo(220)
        assertThat(withFactor(0f, showLabels = true)).isEqualTo(compact(showLabels = true))
    }

    @Test
    fun `un facteur de 0,5 sans étiquette donne la moyenne des deux cellules`() {
        // (220 + 342) / 2 = 281
        assertThat(withFactor(0.5f, showLabels = false)).isEqualTo(281)
    }

    @Test
    fun `avec les étiquettes, la cellule complète ajoute la hauteur du texte`() {
        assertThat(full(showLabels = true)).isEqualTo(342 + label)
    }

    @Test
    fun `avec les étiquettes, la place sous l'icône contient l'écart et le texte pour tous les facteurs`() {
        // L'icône est centrée dans la cellule et l'étiquette pend en dessous : sinon le texte est coupé.
        for (step in 0..15) {
            val cell = withFactor(step / 10f, showLabels = true)
            assertThat((cell - icon) / 2).isAtLeast(gap + label)
        }
    }

    @Test
    fun `la cellule compacte n'est jamais plus grande que la cellule complète`() {
        for (iconSize in listOf(60, 100, 150, 195, 240)) {
            for (showLabels in listOf(false, true)) {
                val fullSize = DockCellSize.calculate(iconSize, label, showLabels, minTouch)
                assertThat(withFactor(0f, showLabels, iconSize)).isAtMost(fullSize)
            }
        }
    }

    @Test
    fun `la zone tactile minimale est toujours respectée`() {
        val smallIcon = 100
        for (factor in listOf(0f, 0.5f, 1f, DockCellSize.MAX_TOP_FACTOR)) {
            assertThat(withFactor(factor, showLabels = false, iconSize = smallIcon)).isAtLeast(minTouch)
        }
        assertThat(withFactor(0f, showLabels = false, iconSize = smallIcon)).isEqualTo(minTouch)
    }

    @Test
    fun `la hauteur ne diminue jamais quand le facteur augmente`() {
        for (showLabels in listOf(false, true)) {
            var previous = 0
            for (step in 0..15) {
                val height = withFactor(step / 10f, showLabels)
                assertThat(height).isAtLeast(previous)
                previous = height
            }
            assertThat(withFactor(DockCellSize.MAX_TOP_FACTOR, showLabels))
                .isGreaterThan(withFactor(1f, showLabels))
        }
    }

    @Test
    fun `un facteur hors limites est ramené entre 0 et le maximum`() {
        assertThat(withFactor(-3f)).isEqualTo(withFactor(0f))
        assertThat(withFactor(10f)).isEqualTo(withFactor(DockCellSize.MAX_TOP_FACTOR))
    }

    @Test
    fun `un facteur invalide laisse la cellule complète`() {
        assertThat(withFactor(Float.NaN)).isEqualTo(full(showLabels = false))
    }
}
