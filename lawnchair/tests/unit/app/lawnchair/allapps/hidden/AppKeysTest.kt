package app.lawnchair.allapps.hidden

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AppKeysTest {

    @Test
    fun `la clé d'application ignore le composant`() {
        assertThat(appKeyOfComponentKey("com.android.chrome/com.google.android.apps.chrome.Main#0"))
            .isEqualTo("com.android.chrome#0")
    }

    @Test
    fun `le nom de classe abrégé est accepté`() {
        assertThat(appKeyOfComponentKey("com.example/.Main#10")).isEqualTo("com.example#10")
    }

    @Test
    fun `une classe interne ne perturbe pas la clé`() {
        assertThat(appKeyOfComponentKey("com.google.android.youtube/com.google.android.youtube.app.honeycomb.Shell\$HomeActivity#0"))
            .isEqualTo("com.google.android.youtube#0")
    }

    @Test
    fun `une clé d'application est déjà normalisée`() {
        assertThat(appKeyOfComponentKey("com.google.android.gm#0")).isEqualTo("com.google.android.gm#0")
    }

    @Test
    fun `l'identifiant d'utilisateur est conservé`() {
        assertThat(appKeyOfComponentKey("com.example/.Main#0")).isEqualTo("com.example#0")
        assertThat(appKeyOfComponentKey("com.example/.Main#10")).isEqualTo("com.example#10")
        assertThat(appKeyOfComponentKey("com.example/.Main#10")).isNotEqualTo(appKeyOfComponentKey("com.example/.Main#0"))
    }

    @Test
    fun `une clé mal formée donne null`() {
        assertThat(appKeyOfComponentKey("")).isNull()
        assertThat(appKeyOfComponentKey("sans-séparateur")).isNull()
        assertThat(appKeyOfComponentKey("#0")).isNull()
        assertThat(appKeyOfComponentKey("com.example/.Main#")).isNull()
        assertThat(appKeyOfComponentKey("/.Main#0")).isNull()
    }

    @Test
    fun `appKeyOf assemble le paquet et l'utilisateur`() {
        assertThat(appKeyOf("com.example", 0)).isEqualTo("com.example#0")
        assertThat(appKeyOf("com.example", 10)).isEqualTo("com.example#10")
    }

    @Test
    fun `appKeyOf et appKeyOfComponentKey produisent le même format`() {
        assertThat(appKeyOfComponentKey("com.example/.Main#10")).isEqualTo(appKeyOf("com.example", 10))
    }

    @Test
    fun `plusieurs composants d'un même paquet donnent une seule clé`() {
        val keys = appKeysOf(
            listOf(
                "com.example/.Main#0",
                "com.example/.Settings#0",
                "com.other/.Main#0",
            ),
        )
        assertThat(keys).containsExactly("com.example#0", "com.other#0")
    }

    @Test
    fun `les clés mal formées sont ignorées`() {
        val keys = appKeysOf(listOf("com.example/.Main#0", "", "n'importe quoi", "#1"))
        assertThat(keys).containsExactly("com.example#0")
    }

    @Test
    fun `un ensemble vide donne un ensemble vide`() {
        assertThat(appKeysOf(emptyList())).isEmpty()
    }
}
