package tachiyomi.domain.manga.interactor

import tachiyomi.core.common.util.TakimiTitleEngine

import kotlinx.coroutines.flow.first
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository

class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        val resultMap = LinkedHashMap<Long, MangaWithChapterCount>()
        val targetEditionTags = extractEditionTags(manga.title)

        suspend fun collectByTitle(rawTitle: String) {
            val clean = rawTitle.trim()
            if (clean.length < 2) return
            val hits = mangaRepository.getDuplicateLibraryManga(manga.id, clean.lowercase())
            for (hit in hits) {
                if (hit.manga.id != manga.id &&
                    hit.manga.id !in resultMap &&
                    extractEditionTags(hit.manga.title) == targetEditionTags
                ) {
                    resultMap[hit.manga.id] = hit
                }
            }
        }

        collectByTitle(manga.title)
        if (manga.ogTitle.isNotBlank() && !manga.ogTitle.equals(manga.title, ignoreCase = true)) {
            collectByTitle(manga.ogTitle)
        }

        val targetAllTitles = buildList {
            add(manga.title)
            if (manga.ogTitle.isNotBlank() && manga.ogTitle != manga.title) add(manga.ogTitle)
            addAll(extractAltTitles(manga.description))
        }
        val targetNorms = targetAllTitles.map { normalizeTitle(it) }.filter { it.length >= 4 }.toSet()
        val targetCompacts = targetNorms.map { it.replace(" ", "") }.filter { it.length >= 6 }.toSet()

        if (targetNorms.isNotEmpty()) {
            val library = runCatching { mangaRepository.getLibraryMangaAsFlow().first() }
                .getOrDefault(emptyList())
                .distinctBy { it.manga.id }

            for (lib in library) {
                val libManga = lib.manga
                if (libManga.id == manga.id || libManga.id in resultMap) continue
                if (extractEditionTags(libManga.title) != targetEditionTags) continue

                val libAllTitles = buildList {
                    add(libManga.title)
                    if (libManga.ogTitle.isNotBlank() && libManga.ogTitle != libManga.title) add(libManga.ogTitle)
                    addAll(extractAltTitles(libManga.description))
                }
                val libNorms = libAllTitles.map { normalizeTitle(it) }.filter { it.length >= 4 }.toSet()
                val libCompacts = libNorms.map { it.replace(" ", "") }.filter { it.length >= 6 }.toSet()

                val matched = targetNorms.any { it in libNorms } || targetCompacts.any { it in libCompacts }
                if (matched) {
                    collectByTitle(libManga.title)
                    if (libManga.id !in resultMap && libManga.ogTitle.isNotBlank()) {
                        collectByTitle(libManga.ogTitle)
                    }
                }
            }
        }

        return resultMap.values.toList()
    }

    companion object {
        private fun normalizeTitle(raw: String): String = TakimiTitleEngine.normalize(raw)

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

        private fun extractAltTitles(description: String?): List<String> = TakimiTitleEngine.extractAltTitles(description)
    }
}
