package tachiyomi.domain.manga.interactor

import tachiyomi.core.common.util.TakimiTitleEngine
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.model.workTitles
import tachiyomi.domain.manga.repository.MangaRepository

class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        val targetEditionTags = TakimiTitleEngine.editionTags(manga.ogTitle.ifBlank { manga.title })
        val targetTitles = manga.workTitles()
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
                if (TakimiTitleEngine.editionTags(candidate.ogTitle.ifBlank { candidate.title }) != targetEditionTags) return@mapNotNull null

                val candidateTitles = candidate.workTitles()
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
}
