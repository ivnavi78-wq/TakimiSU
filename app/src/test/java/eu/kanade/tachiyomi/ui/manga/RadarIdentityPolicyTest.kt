package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.TakimiTitleEngine

class RadarIdentityPolicyTest {
    // Synthetic metadata fixture using the reported title aliases; no live extension response.
    private val aliases = listOf("The King of Soloplay", "Emperor of Solo Play", "솔플의 제왕")

    private fun accepts(titles: List<String>, author: String? = null, remoteAuthor: String? = null): Boolean =
        RadarIdentityPolicy.accepts(aliases, titles, author, remoteAuthor, null, null)

    @Test
    fun `declared Soloplay aliases match without guessing translations`() {
        check(accepts(listOf("Emperor of Solo Play")))
        check(accepts(listOf("솔플의 제왕")))
        val declared = TakimiTitleEngine.extractAltTitles("Alternative titles: Emperor of Solo Play / 솔플의 제왕")
        check(accepts(listOf("Fixture localized title") + declared))
        check(!RadarIdentityPolicy.accepts(listOf("The King of Soloplay"), listOf("Emperor of Solo Play"), null, null, null, null))
    }

    // KMK -->
    @Test
    fun sharedAliasesCannotHideASequelOrProveIdentityAlone() {
        check(!accepts(listOf("Unrelated work", "Emperor of Solo Play")))
        check(accepts(listOf("Unrelated heading", "Emperor of Solo Play"), "Fixture Author", "Fixture Author"))
        check(!accepts(listOf("Emperor of Solo Play 2", "The King of Soloplay"), "Fixture Author", "Fixture Author"))
        check(!accepts(listOf("Emperor of Solo Play (Novel)", "The King of Soloplay")))
    }
    // KMK <--

    @Test
    fun `similar titles sequels and fuzzy spelling are not identity`() {
        check(!accepts(listOf("The King of Soloplay 2")))
        check(!accepts(listOf("The King of Solo Games")))
        check(!accepts(listOf("The King of Solopla")))
        check(!accepts(listOf("Solo Leveling")))
    }

    @Test
    fun `compact spelling needs creator agreement and conflicting creators veto aliases`() {
        check(!accepts(listOf("The King of Solo Play")))
        check(accepts(listOf("The King of Solo Play"), "Fixture Author", "Fixture Author"))
        check(!accepts(listOf("솔플의 제왕"), "Fixture Author", "Different Author"))
    }
}
