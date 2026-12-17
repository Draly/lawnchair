package app.lawnchair.allapps.hidden

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class HiddenPagePlannerTest {

    // region pages

    @Test
    fun `sans application masquée, seule la page principale existe`() {
        assertThat(HiddenPagePlanner.pages(hasHidden = false, hasSecured = false))
            .containsExactly(HiddenPage.MAIN)
    }

    @Test
    fun `les pages suivent l'ordre principale, masquées, sécurisées`() {
        assertThat(HiddenPagePlanner.pages(hasHidden = true, hasSecured = true))
            .containsExactly(HiddenPage.MAIN, HiddenPage.HIDDEN, HiddenPage.SECURED)
            .inOrder()
    }

    @Test
    fun `une page vide est omise`() {
        assertThat(HiddenPagePlanner.pages(hasHidden = true, hasSecured = false))
            .containsExactly(HiddenPage.MAIN, HiddenPage.HIDDEN)
            .inOrder()
        assertThat(HiddenPagePlanner.pages(hasHidden = false, hasSecured = true))
            .containsExactly(HiddenPage.MAIN, HiddenPage.SECURED)
            .inOrder()
    }

    // endregion

    // region resolve

    @Test
    fun `la page courante est conservée tant qu'elle existe`() {
        val all = listOf(HiddenPage.MAIN, HiddenPage.HIDDEN, HiddenPage.SECURED)
        for (page in all) {
            assertThat(HiddenPagePlanner.resolve(page, all)).isEqualTo(page)
        }
    }

    @Test
    fun `la page sécurisée disparue replie sur la page masquée`() {
        val pages = listOf(HiddenPage.MAIN, HiddenPage.HIDDEN)
        assertThat(HiddenPagePlanner.resolve(HiddenPage.SECURED, pages)).isEqualTo(HiddenPage.HIDDEN)
    }

    @Test
    fun `une page disparue sans voisine replie sur la page principale`() {
        val onlyMain = listOf(HiddenPage.MAIN)
        assertThat(HiddenPagePlanner.resolve(HiddenPage.SECURED, onlyMain)).isEqualTo(HiddenPage.MAIN)
        assertThat(HiddenPagePlanner.resolve(HiddenPage.HIDDEN, onlyMain)).isEqualTo(HiddenPage.MAIN)

        val mainAndSecured = listOf(HiddenPage.MAIN, HiddenPage.SECURED)
        assertThat(HiddenPagePlanner.resolve(HiddenPage.HIDDEN, mainAndSecured)).isEqualTo(HiddenPage.MAIN)
    }

    // endregion

    // region canStartDrag

    @Test
    fun `aucun geste sans page masquée`() {
        assertThat(
            HiddenPagePlanner.canStartDrag(pageIndex = 0, pageCount = 1, towardNext = true, mainCanScrollForward = false),
        ).isFalse()
    }

    @Test
    fun `depuis la page principale, seul le sens suivant démarre le geste`() {
        assertThat(
            HiddenPagePlanner.canStartDrag(pageIndex = 0, pageCount = 3, towardNext = true, mainCanScrollForward = false),
        ).isTrue()
        assertThat(
            HiddenPagePlanner.canStartDrag(pageIndex = 0, pageCount = 3, towardNext = false, mainCanScrollForward = false),
        ).isFalse()
    }

    @Test
    fun `les onglets perso et pro gardent le balayage tant qu'ils ont une page à parcourir`() {
        assertThat(
            HiddenPagePlanner.canStartDrag(pageIndex = 0, pageCount = 3, towardNext = true, mainCanScrollForward = true),
        ).isFalse()
    }

    @Test
    fun `depuis une page masquée, les deux sens appartiennent au geste`() {
        for (towardNext in listOf(true, false)) {
            for (mainCanScroll in listOf(true, false)) {
                assertThat(
                    HiddenPagePlanner.canStartDrag(
                        pageIndex = 1,
                        pageCount = 3,
                        towardNext = towardNext,
                        mainCanScrollForward = mainCanScroll,
                    ),
                ).isTrue()
            }
        }
    }

    // endregion

    // region settleIndex

    @Test
    fun `sans jet, la page la plus proche l'emporte`() {
        assertThat(settle(position = 0.6f, start = 0, velocity = 0f)).isEqualTo(1)
        assertThat(settle(position = 0.4f, start = 0, velocity = 0f)).isEqualTo(0)
        assertThat(settle(position = 0.9f, start = 1, velocity = 100f)).isEqualTo(1)
    }

    @Test
    fun `un jet change de page même sans avoir dépassé la moitié`() {
        assertThat(settle(position = 0.1f, start = 0, velocity = 900f)).isEqualTo(1)
        assertThat(settle(position = 0.9f, start = 1, velocity = -900f)).isEqualTo(0)
    }

    @Test
    fun `le seuil de jet est inclus`() {
        assertThat(settle(position = 0.1f, start = 0, velocity = FLING)).isEqualTo(1)
        assertThat(settle(position = 0.1f, start = 0, velocity = FLING - 1f)).isEqualTo(0)
    }

    @Test
    fun `un balayage ne franchit qu'une page`() {
        assertThat(settle(position = 1.9f, start = 0, velocity = 0f)).isEqualTo(1)
        assertThat(settle(position = 0.1f, start = 2, velocity = 0f)).isEqualTo(1)
        assertThat(settle(position = 1.0f, start = 0, velocity = 5000f)).isEqualTo(1)
    }

    @Test
    fun `l'index reste dans les bornes aux extrémités`() {
        assertThat(settle(position = -0.3f, start = 0, velocity = -900f)).isEqualTo(0)
        assertThat(settle(position = 2.3f, start = 2, velocity = 900f)).isEqualTo(2)
        assertThat(settle(position = 0f, start = 0, velocity = 900f, pageCount = 1)).isEqualTo(0)
    }

    // endregion

    // region dragPosition

    @Test
    fun `la position suit le doigt entre deux pages`() {
        assertThat(HiddenPagePlanner.dragPosition(raw = 0.5f, startIndex = 0, pageCount = 3)).isEqualTo(0.5f)
        assertThat(HiddenPagePlanner.dragPosition(raw = 1.25f, startIndex = 1, pageCount = 3)).isEqualTo(1.25f)
    }

    @Test
    fun `la position est bornée à une page du départ`() {
        assertThat(HiddenPagePlanner.dragPosition(raw = 5f, startIndex = 1, pageCount = 4)).isEqualTo(2f)
        assertThat(HiddenPagePlanner.dragPosition(raw = -4f, startIndex = 2, pageCount = 4)).isEqualTo(1f)
    }

    @Test
    fun `résistance au-delà de la première page`() {
        assertThat(HiddenPagePlanner.dragPosition(raw = -0.5f, startIndex = 0, pageCount = 3))
            .isWithin(EPSILON).of(-0.15f)
    }

    @Test
    fun `résistance au-delà de la dernière page`() {
        assertThat(HiddenPagePlanner.dragPosition(raw = 3f, startIndex = 2, pageCount = 3))
            .isWithin(EPSILON).of(2.3f)
    }

    // endregion

    @Test
    fun `l'axe du geste est perpendiculaire à l'axe de défilement`() {
        assertThat(ScrollAxis.VERTICAL.perpendicular).isEqualTo(ScrollAxis.HORIZONTAL)
        assertThat(ScrollAxis.HORIZONTAL.perpendicular).isEqualTo(ScrollAxis.VERTICAL)
    }

    private fun settle(position: Float, start: Int, velocity: Float, pageCount: Int = 3): Int = HiddenPagePlanner.settleIndex(
        position = position,
        startIndex = start,
        forwardVelocity = velocity,
        flingThreshold = FLING,
        pageCount = pageCount,
    )

    private companion object {
        const val FLING = 500f
        const val EPSILON = 1e-4f
    }
}
