package tachiyomi.domain.manga.interactor

import kotlinx.coroutines.flow.first
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import java.text.Normalizer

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
        private val bracketNoiseRegex = Regex("""\[[^\]]*\]|\([^)]*\)|\{[^}]*\}""")
        private val nonWordRegex = Regex("""[^\p{L}\p{N}]+""")
        private val multiSpaceRegex = Regex("""\s+""")
        private val headerRegex = Regex(
            """^(?:альтернативн\p{L}*\s+названи\p{L}*|други\p{L}*\s+названи\p{L}*|синоним\p{L}*|alternative\s+titles?|alt\.?\s+titles?|also\s+known\s+as|associated\s+names?|other\s+names?)\s*[:：\-]?\s*(.*)$""",
            RegexOption.IGNORE_CASE,
        )
        private val metaLineRegex = Regex(
            """^(?:original|translated|publication|updated|status|statistics|score|rating|votes|follows|reviews|comments|chapters|description|external\s+links?|uploaders?|author|artist|genres?|tags?|year|type|serialization|publisher|source|статус|автор|художник|жанры?|теги|год|перевод|издатель|описание|ссылки|глав)\s*[:：]""",
            RegexOption.IGNORE_CASE,
        )
        private val bulletStartRegex = Regex("""^[•·\-–—*◦▪‣]\s*""")
        private val ALT_STOP_WORDS = setOf(
            "описание", "нет описания", "описание отсутствует", "синопсис", "сюжет",
            "манга", "манхва", "маньхуа", "вебтун", "комикс", "ранобэ", "новелла",
            "от переводчика", "примечание", "перевод", "онгоинг", "завершено", "завершен",
            "продолжается", "приостановлено", "заморожено", "неизвестно", "отсутствует",
            "description", "synopsis", "summary", "ongoing", "completed", "hiatus",
            "manhwa", "manhua", "manga", "webtoon", "comic", "novel", "unknown", "none", "n/a",
        )

        private fun normalizeTitle(raw: String): String {
            val decomposed = Normalizer.normalize(raw.lowercase(), Normalizer.Form.NFD)
            return decomposed
                .replace(Regex("""\p{Mn}+"""), "")
                .replace(bracketNoiseRegex, " ")
                .replace('ё', 'е')
                .replace(nonWordRegex, " ")
                .replace(multiSpaceRegex, " ")
                .trim()
        }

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

        private fun extractAltTitles(description: String?): List<String> {
            if (description.isNullOrBlank()) return emptyList()
            val lines = description.lines().map { it.trim() }
            val rawChunks = mutableListOf<String>()

            val firstIdx = lines.indexOfFirst { it.isNotBlank() }
            if (firstIdx >= 0) {
                val firstLine = lines[firstIdx]
                val secondLine = lines.drop(firstIdx + 1).firstOrNull { it.isNotBlank() }.orEmpty()
                val looksLikeMetaNext = secondLine.startsWith("★") ||
                    secondLine.startsWith("☆") ||
                    secondLine.lowercase().startsWith("альтернатив") ||
                    secondLine.lowercase().startsWith("другие назван") ||
                    secondLine.lowercase().contains("голосов")
                val looksLikeTitleLine = firstLine.length in 3..78 &&
                    '★' !in firstLine &&
                    '☆' !in firstLine &&
                    '.' !in firstLine &&
                    '!' !in firstLine &&
                    '?' !in firstLine &&
                    "http" !in firstLine.lowercase() &&
                    firstLine.count { it == ',' } <= 1 &&
                    !metaLineRegex.containsMatchIn(firstLine) &&
                    looksLikeMetaNext
                if (looksLikeTitleLine && headerRegex.matchEntire(firstLine) == null) {
                    rawChunks.add(firstLine)
                }
            }

            var i = 0
            while (i < lines.size) {
                val m = headerRegex.matchEntire(lines[i])
                if (m != null) {
                    val inlineRest = m.groupValues.getOrNull(1).orEmpty().trim()
                    if (inlineRest.isNotEmpty()) {
                        rawChunks.add(inlineRest)
                    } else {
                        var j = i + 1
                        if (j < lines.size && lines[j].isBlank()) j++
                        val blockStart = j
                        var collected = 0
                        while (j < lines.size && j < blockStart + 40) {
                            val nextLine = lines[j]
                            if (nextLine.isBlank()) {
                                if (collected > 0) break
                                j++
                                continue
                            }
                            if (metaLineRegex.containsMatchIn(nextLine)) break
                            val isBullet = bulletStartRegex.containsMatchIn(nextLine) || nextLine.endsWith("•")
                            if (!isBullet && collected >= 4) break
                            if (!isBullet && nextLine.length > 140 && '/' !in nextLine && '|' !in nextLine && ';' !in nextLine) break
                            rawChunks.add(nextLine)
                            collected++
                            j++
                        }
                        i = j - 1
                    }
                }
                i++
            }

            return rawChunks
                .flatMap { it.split('/', '|', ';', '•') }
                .map { part ->
                    part.trim()
                        .replace(bulletStartRegex, "")
                        .trim('"', '\'', '«', '»', '-', '–', '—', '*', '·', '•')
                        .replace(multiSpaceRegex, " ")
                        .trim()
                }
                .filter { part ->
                    val low = part.lowercase()
                    part.length in 3..85 &&
                        !metaLineRegex.containsMatchIn(part) &&
                        "http" !in low &&
                        low !in ALT_STOP_WORDS
                }
                .distinct()
        }
    }
}
