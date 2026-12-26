package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class RadarTitleQueriesTest {
    @Test
    fun sourceAndAliasesPrecedeGeneratedQueries() {
        val local = "Длинное местное название из семи разных слов (архив)"
        val source = "The King of Soloplay"
        val aliases = listOf("솔플의 제왕", "Emperor of Solo Play", "Император одиночной игры")
        val queries = radarTitleQueries(source, local, aliases)
        assertEquals(listOf(source, local, aliases[2], aliases[1], aliases[0]), queries.take(5))
        assertTrue("Длинное местное название" !in queries && "семи разных слов" !in queries)
    }

    @Test
    fun preservesBothSpellingsAndCollapsesWhitespaceWithoutLosingOtherNames() {
        val queries = radarTitleQueries("  Чёрный\u00a0  рыцарь ", "чёрный рыцарь", listOf("Черный рыцарь", " Ёж\tв\nтумане "))
        assertEquals(listOf("Черный рыцарь", "Еж в тумане", "Чёрный рыцарь", "Ёж в тумане"), queries)
        assertEquals(listOf("北斗"), radarTitleQueries("  ", "!!", listOf("?", "北斗")))
        assertTrue(radarTitleQueries("", "—", listOf("!")).isEmpty())
    }

    @Test
    fun separatesCompositeHeadingsButKeepsLiteralSlashes() {
        val queries = radarTitleQueries("Север ／ North ｜ 北斗", "")
        assertEquals(listOf("Север / North | 北斗", "Север", "North", "北斗"), queries)
        assertEquals(listOf("Star/Light"), radarTitleQueries("Star/Light", ""))
        assertTrue("North" in radarTitleQueries("North [archive] {draft} (preview)", ""))
    }

    @Test
    fun cannotDropOrExchangeAnInstallmentWhenShortening() {
        val title = "Вторая история о звёздах (Сезон 2)"
        val queries = radarTitleQueries(title, "Вторая история о звёздах", listOf("Stars Season 1", "Stars 2nd season", "Stars Remake"))
        assertEquals(listOf("Вторая история о звездах (Сезон 2)", "Stars 2nd season", title), queries)
        assertEquals(listOf("Башня 2", "Tower 02"), radarTitleQueries("Башня ２", "Башня", listOf("Tower 02", "Башня 3")))
        assertEquals(listOf("The Hero (Remake)"), radarTitleQueries("The Hero (Remake)", "The Hero", listOf("The Hero (Novel)")))
    }

    @Test
    fun limitsDistinctRequestsAndUsesFragmentsOnlyAsLastResort() {
        val aliases = List(15) { "Alias $it" }
        assertEquals(listOf("Original", "Local") + aliases.take(5), radarTitleQueries("Original", "Local", aliases))
        val crowded = radarTitleQueries("Путь героя", "Тёмная звезда", aliases)
        assertEquals(7, crowded.size)
        assertTrue("Темная звезда" in crowded && "Тёмная звезда" in crowded)
        assertEquals(listOf("One of the heroes", "One of the", "of the heroes"), radarTitleQueries("One of the heroes", ""))
    }
}
// KMK <--
