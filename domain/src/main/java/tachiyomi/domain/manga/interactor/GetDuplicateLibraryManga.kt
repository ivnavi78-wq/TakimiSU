package tachiyomi.domain.manga.interactor

import tachiyomi.core.common.util.TakimiTitleEngine
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.declaredAliases
import tachiyomi.domain.manga.repository.MangaRepository

class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        // KMK --> Composite headings can support a warning here, never automatic migration.
        val targetTitle = manga.ogTitle.ifBlank { manga.title }
        val targetEditionTags = TakimiTitleEngine.editionTags(targetTitle)
        val targetHeadings = manga.headings()
        val targetNorms = manga.keys(targetHeadings)
        if (targetNorms.isEmpty()) return emptyList()
        val targetCompacts = targetNorms.compactKeys()
        val compactHeadings = targetHeadings.compactKeys()
        // KMK <--

        // Use the actual matching library row rather than searching again by its title.
        // A second SQL lookup may return a different work with the same display name.
        return mangaRepository.getLibraryManga()
            .distinctBy { it.manga.id }
            .mapNotNull { lib ->
                val candidate = lib.manga
                if (candidate.id == manga.id || !candidate.favorite) return@mapNotNull null
                // KMK -->
                val sourceTitle = candidate.ogTitle.ifBlank { candidate.title }
                if (TakimiTitleEngine.editionTags(sourceTitle) != targetEditionTags) return@mapNotNull null

                val headings = candidate.headings()
                val norms = candidate.keys(headings)
                // KMK <--
                val exact = norms.any { it in targetNorms }
                val compact = norms.any { it.replace(" ", "") in targetCompacts }
                if (!exact && !compact) return@mapNotNull null

                val author = TakimiTitleEngine.compareCreators(manga.author, candidate.author)
                val artist = TakimiTitleEngine.compareCreators(manga.artist, candidate.artist)
                val conflict = author == TakimiTitleEngine.CreatorMatch.CONFLICT ||
                    artist == TakimiTitleEngine.CreatorMatch.CONFLICT
                // KMK --> Shared series aliases cannot override a numbered sequel or conflicting credits.
                if (TakimiTitleEngine.differentInstallments(targetTitle, sourceTitle)) return@mapNotNull null
                if (conflict && headings.none { it in targetHeadings }) return@mapNotNull null
                val corroborated = author == TakimiTitleEngine.CreatorMatch.MATCH ||
                    artist == TakimiTitleEngine.CreatorMatch.MATCH
                if (!corroborated && headings.none { it in targetNorms || it.replace(" ", "") in targetCompacts } &&
                    norms.none { it in targetHeadings || it.replace(" ", "") in compactHeadings } &&
                    norms.count { it in targetNorms } < 2
                ) {
                    return@mapNotNull null
                }
                // KMK <--

                MangaWithChapterCount(candidate, lib.totalChapters)
            }
    }

    // KMK -->
    private fun Manga.headings(): Set<String> =
        listOf(ogTitle, title).distinct()
            .flatMap { listOf(it) + TakimiTitleEngine.displayAliases(it) }
            .map(TakimiTitleEngine::normalize).filter { it.length >= 2 }.toSet()

    private fun Set<String>.compactKeys() = map { it.replace(" ", "") }.filter { it.length >= 6 }.toSet()

    private fun Manga.keys(headings: Set<String>): Set<String> =
        headings + declaredAliases().map(TakimiTitleEngine::normalize).filter { it.length >= 2 }
    // KMK <--
}
