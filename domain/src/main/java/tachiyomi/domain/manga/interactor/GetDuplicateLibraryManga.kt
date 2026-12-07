package tachiyomi.domain.manga.interactor

import tachiyomi.core.common.util.TakimiTitleEngine

import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository

class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        val targetEditionTags = extractEditionTags(manga.title)
        val targetTitles = titlesOf(manga)
        val targetNorms = targetTitles.map(TakimiTitleEngine::normalize).filter { it.length >= 2 }.toSet()
        if (targetNorms.isEmpty()) return emptyList()
        val targetCompacts = targetNorms.map { it.replace(" ", "") }.filter { it.length >= 6 }.toSet()

        // Use the actual matching library row rather than searching again by its title.
        // A second SQL lookup may return a different work with the same display name.
        return mangaRepository.getLibraryManga()
            .distinctBy { it.manga.id }
            .mapNotNull { lib ->
                val candidate = lib.manga
                if (candidate.id == manga.id || !candidate.favorite) return@mapNotNull null
                if (extractEditionTags(candidate.title) != targetEditionTags) return@mapNotNull null

                val candidateTitles = titlesOf(candidate)
                val norms = candidateTitles.map(TakimiTitleEngine::normalize).filter { it.length >= 2 }.toSet()
                val exact = norms.any { it in targetNorms }
                val compact = norms.any { it.replace(" ", "") in targetCompacts }
                if (!exact && !compact) return@mapNotNull null

                val author = TakimiTitleEngine.compareCreators(manga.author, candidate.author)
                val artist = TakimiTitleEngine.compareCreators(manga.artist, candidate.artist)
                val conflict = author == TakimiTitleEngine.CreatorMatch.CONFLICT ||
                    artist == TakimiTitleEngine.CreatorMatch.CONFLICT
                // Keep exact names as manual warnings even when credits differ.
                // Do not accept weaker compact-only matches with conflicting credits.
                if (!exact && conflict) return@mapNotNull null

                MangaWithChapterCount(candidate, lib.totalChapters)
            }
    }

    private fun titlesOf(manga: Manga): List<String> =
        (listOf(manga.title, manga.ogTitle) + TakimiTitleEngine.extractAltTitles(manga.description))
            .filter { it.isNotBlank() }
            .distinct()

    companion object {
        private fun extractEditionTags(raw: String): Set<String> {
            val low = raw.lowercase()
            val tags = mutableSetOf<String>()
            if (Regex("""(?:\bremake\b|ремейк|римейк)""").containsMatchIn(low)) tags += "remake"
            if (Regex("""(?:\breboot\b|ребут|перезапуск)""").containsMatchIn(low)) tags += "reboot"
            if (Regex("""(?:\bnovel\b|\bln\b|новелл|ранобэ)""").containsMatchIn(low)) tags += "novel"
            if (Regex("""(?:spin[\s-]?off|спин[\s-]?офф|ответвлен)""").containsMatchIn(low)) tags += "spinoff"
            if (Regex("""(?:one[\s-]?shot|ваншот|сингл)""").containsMatchIn(low)) tags += "oneshot"
            if (Regex("""(?:\banthology\b|антологи)""").containsMatchIn(low)) tags += "anthology"
            if (Regex("""(?:\bdoujinshi\b|додзинси|fan[\s-]?comic|фан[\s-]?комикс)""").containsMatchIn(low)) tags += "doujin"
            if (Regex("""(?:\bcolored\b|\bfull\s*color\b|цветн\p{L}*|в\s+цвете)""").containsMatchIn(low)) tags += "colored"
            if (Regex("""(?:\bsequel\b|сиквел|\bprequel\b|приквел)""").containsMatchIn(low)) tags += "sequel"
            return tags
        }
    }
}
