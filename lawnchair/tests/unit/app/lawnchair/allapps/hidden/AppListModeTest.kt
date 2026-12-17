package app.lawnchair.allapps.hidden

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppListModeTest {

    @Test
    fun `la liste principale exclut les applications masquées`() {
        assertThat(AppListMode.MAIN.accepts(hidden = false, secured = false)).isTrue()
        assertThat(AppListMode.MAIN.accepts(hidden = false, secured = true)).isTrue()
        assertThat(AppListMode.MAIN.accepts(hidden = true, secured = false)).isFalse()
        assertThat(AppListMode.MAIN.accepts(hidden = true, secured = true)).isFalse()
    }

    @Test
    fun `la page masquée ne montre que les applications masquées non sécurisées`() {
        assertThat(AppListMode.HIDDEN_PLAIN.accepts(hidden = true, secured = false)).isTrue()
        assertThat(AppListMode.HIDDEN_PLAIN.accepts(hidden = true, secured = true)).isFalse()
        assertThat(AppListMode.HIDDEN_PLAIN.accepts(hidden = false, secured = false)).isFalse()
        assertThat(AppListMode.HIDDEN_PLAIN.accepts(hidden = false, secured = true)).isFalse()
    }

    @Test
    fun `la page sécurisée ne montre que les applications masquées et sécurisées`() {
        assertThat(AppListMode.HIDDEN_SECURED.accepts(hidden = true, secured = true)).isTrue()
        assertThat(AppListMode.HIDDEN_SECURED.accepts(hidden = true, secured = false)).isFalse()
        assertThat(AppListMode.HIDDEN_SECURED.accepts(hidden = false, secured = true)).isFalse()
        assertThat(AppListMode.HIDDEN_SECURED.accepts(hidden = false, secured = false)).isFalse()
    }

    @Test
    fun `chaque application apparaît dans une seule liste`() {
        for (hidden in listOf(true, false)) {
            for (secured in listOf(true, false)) {
                val accepting = AppListMode.entries.filter { it.accepts(hidden, secured) }
                assertThat(accepting).hasSize(1)
            }
        }
    }

    @Test
    fun `seules les deux pages masquées sont des pages masquées`() {
        assertThat(AppListMode.MAIN.isHiddenPage).isFalse()
        assertThat(AppListMode.HIDDEN_PLAIN.isHiddenPage).isTrue()
        assertThat(AppListMode.HIDDEN_SECURED.isHiddenPage).isTrue()
    }
}
