package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.ui.library.AuditMangaSnapshot
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import kotlinx.coroutines.runBlocking
import mihon.feature.migration.list.search.BaseSmartSearchEngine
import org.junit.jupiter.api.Test
import tachiyomi.core.common.util.TakimiTitleEngine

// KMK -->
class WorkIdentityIntegrationTest {
    private val title = "The King of Soloplay"
    private val alternative = "Emperor of Solo Play"
    private val aliases = TakimiTitleEngine.aliases("Edited description", "Alternative titles: $alternative / 솔플의 제왕")

    private class Search : BaseSmartSearchEngine<String>() {
        override fun getTitle(result: String) = result
        override fun rejectAmbiguousResults() = true

        suspend fun find(primary: String, refs: List<String>, remote: String, deep: Boolean): String? {
            val action: suspend (String) -> List<String> = { query -> if (query.equals(remote, true)) listOf(remote) else emptyList() }
            return if (deep) deepSearch(action, primary, refs) else regularSearch(action, primary, refs)
        }
    }

    @Test
    fun aliasesAcrossSearchAndAudit() = runBlocking {
        check(alternative in aliases && "솔플의 제왕" in aliases)
        val source = AuditMangaSnapshot(1, 1, title, true, false, emptyList(), 1.0, 1, 1, aliases)
        val other = source.copy(mangaId = 2, sourceId = 2, title = alternative, sourceTitle = alternative, altTitles = emptyList())
        check(TakimiLibraryAudit.findPotentialDuplicates(listOf(source, other)).single().secondMangaId == 2L)
        for (different in listOf("Season 2", "시즌 2", "第２季", "(Novel)", "Remake", "Спин-офф")) {
            val sequel = other.copy(sourceTitle = "$alternative $different")
            check(TakimiLibraryAudit.findPotentialDuplicates(listOf(source, sequel)).isEmpty())
        }
        for (deep in listOf(false, true)) {
            check(Search().find(title, aliases, alternative, deep) == alternative)
            check(Search().find(title, emptyList(), alternative, deep) == null)
        }
    }

    @Test
    fun declaredPublicCatalogFields() {
        // Title metadata from Webtoon Central and OniSaga, with the two list formats preserved.
        val column = "Alternative | The Emperor of Solo Play, The King of Soloplay, ราชาแห่งโซโล่เพลเยอร์, 单刷之王, 單刷王者, 孤独《ソロプレイ》の帝王, 솔플의 제왕"
        val row = "Alternative titles: 솔플의 제왕 · The Emperor of Solo Play · The King of Solo Play"
        val original = TakimiTitleEngine.aliases("Edited description", column)
        check(original.size == 7 && title in original && "솔플의 제왕" in original)
        check("The King of Solo Play" in TakimiTitleEngine.extractAltTitles(row))
        check(TakimiTitleEngine.extractAltTitles("Alternative: Run, Hero, Run") == listOf("Run, Hero, Run"))
        check(TakimiTitleEngine.extractAltTitles("Alternative: Yes, My Lord") == listOf("Yes, My Lord"))
        check(TakimiTitleEngine.extractAltTitles("Alternative titles: Run, Hero, Run / A·B·C") == listOf("Run, Hero, Run", "A·B·C"))
        check(TakimiTitleEngine.extractAltTitles("Alternative paths lead to another world").isEmpty())
        val source = AuditMangaSnapshot(1, 1, alternative, true, false, emptyList(), 1.0, 1, 1, original)
        val other = source.copy(mangaId = 2, title = title, sourceTitle = title, altTitles = emptyList())
        check(TakimiLibraryAudit.findPotentialDuplicates(listOf(source, other)).single().secondMangaId == 2L)
    }

    @Test
    fun equalAliasesMustNotOverrideDifferentWorkEvidence() {
        val tags = listOf("Season 02", "Сезон 2", "시즌 2", "第２季", "シーズン 2")
        check(tags.map(TakimiTitleEngine::editionTags).distinct().single() == setOf("season-2"))
        check(!TakimiTitleEngine.identityEvidence(aliases, listOf(alternative), "Alpha", "Beta", null, null).confirmed)
        check(!TakimiTitleEngine.identityEvidence(listOf(title), listOf("The King of Solo Play"), null, null, null, null).confirmed)
    }

    // KMK -->
    @Test
    fun aliasesRequireARealFieldAndStopAtMetadata() {
        val html = "<b>Другие названия:</b><br>• Star/Light<br>• Лунный путь<br>Сюжет: общая строка"
        check(TakimiTitleEngine.extractAltTitles(html) == listOf("Star/Light", "Лунный путь"))
        val row = "[b]Альт. названия:[/b] Star/Light / Два, три! | 星の道 · 밤하늘"
        check(TakimiTitleEngine.extractAltTitles(row) == listOf("Star/Light", "Два, три!", "星の道", "밤하늘"))
        check(TakimiTitleEngine.extractAltTitles("Только у нас\n★ 4.8\nДругие названия: Север") == listOf("Север"))
        check(TakimiTitleEngine.extractAltTitles("Синонимы добра и зла").isEmpty())
        check(TakimiTitleEngine.extractAltTitles("Alternative titles: https://example.org/title").isEmpty())
        check(TakimiTitleEngine.extractAltTitles("Иные истории\nДругие названия:\nАметист\nОписание\nДва мира") == listOf("Аметист"))
    }

    @Test
    fun auditSeparatesSeriesAndOnlyPreselectsCorroboratedMatches() {
        fun row(id: Long, name: String, vararg titles: String) =
            AuditMangaSnapshot(id, id, name, true, false, emptyList(), 1.0, 1, 1, titles.toList())
        fun matches(a: AuditMangaSnapshot, b: AuditMangaSnapshot) = TakimiLibraryAudit.findPotentialDuplicates(listOf(a, b))
        val first = row(1, "Первая звезда", "Star/Light")
        check(matches(first, row(2, "Другая история", "Star/Light")).isEmpty())
        check(matches(first, row(2, "Star/Light")).single().selectedByDefault.not())
        check(matches(first, row(2, "Первая звезда 2", "Star/Light")).isEmpty())
        check(matches(first, row(2, "Первая звезда 2-й сезон", "Star/Light")).isEmpty())
        check(matches(row(1, "Первая звезда / First Star"), row(2, "First Star")).single().selectedByDefault.not())
        check(matches(row(1, "Star/Light"), row(2, "Light")).isEmpty())
        val second = row(2, "Первая звезда")
        check(matches(first.copy(author = "Alex"), second.copy(author = "Alex")).single().selectedByDefault)
        check(!matches(first.copy(author = "Alex"), second.copy(author = "Jane")).single().selectedByDefault)
        val ids = setOf(TakimiTitleEngine.CatalogId(1, 42))
        check(matches(first.copy(catalogIds = ids), row(2, "Other").copy(catalogIds = ids)).single().selectedByDefault)
        check(matches(first.copy(author = "Aster", coverDHash = 4), row(2, "Other").copy(author = "Aster", coverDHash = 5)).size == 1)
    }
    // KMK <--
}
// KMK <--
