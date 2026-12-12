package tachiyomi.core.common.util

import java.text.Normalizer
import java.util.Locale

/**
 * Shared title keys. These are matching signals, not proof of work identity.
 * Keep subtitles, edition words and numbers; never translate or strip them here.
 */
object TakimiTitleEngine {
    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val multiSpaceRegex = Regex("\\s+")

    fun normalize(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(separators, " ")
            .replace(multiSpaceRegex, " ")
            .trim()

    // KMK -->
    private val editionMarkers = listOf(
        "remake" to Regex("""(?:\bremake\b|ремейк|римейк)"""),
        "reboot" to Regex("""(?:\breboot\b|ребут|перезапуск)"""),
        "novel" to Regex("""(?:\bnovel\b|\bln\b|новелл|ранобэ)"""),
        "spinoff" to Regex("""(?:spin[\s-]?off|спин[\s-]?офф|ответвлен)"""),
        "oneshot" to Regex("""(?:one[\s-]?shot|ваншот|сингл)"""),
        "anthology" to Regex("""(?:\banthology\b|антологи)"""),
        "doujin" to Regex("""(?:\bdoujinshi\b|додзинси|fan[\s-]?comic|фан[\s-]?комикс)"""),
        "colored" to Regex("""(?:\bcolored\b|\bfull\s*color\b|цветн\p{L}*|в\s+цвете)"""),
        "sequel" to Regex("""(?:\bsequel\b|сиквел|\bprequel\b|приквел)"""),
    )
    private val season = Regex(
        """(?:(?<![\p{L}\p{N}])(?:season|сезон)|시즌|シーズン)\s*[:.]?\s*(\d+)|第\s*(\d+)\s*[季期]""",
    )

    fun editionTags(raw: String): Set<String> {
        val text = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        return buildSet {
            for ((tag, marker) in editionMarkers) if (marker.containsMatchIn(text)) add(tag)
            for (match in season.findAll(text)) {
                val digits = match.groupValues[1].ifEmpty { match.groupValues[2] }
                add("season-" + digits.trimStart('0').ifEmpty { "0" })
            }
        }
    }

    /** An edited synopsis can add aliases without hiding the source's own declarations. */
    fun aliases(description: String?, original: String?): List<String> {
        val edited = extractAltTitles(description)
        if (description == original || original.isNullOrBlank()) return edited
        return (edited + extractAltTitles(original)).distinct()
    }
    // KMK <--

    fun compact(raw: String): String = normalize(raw).replace(" ", "")

    enum class Match {
        NONE,
        COMPACT,
        NORMALIZED,
    }

    fun compare(first: String, second: String): Match = compareNormalized(normalize(first), normalize(second))

    private fun compareNormalized(a: String, b: String): Match {
        if (a.isEmpty() || b.isEmpty()) return Match.NONE
        if (a == b) return Match.NORMALIZED
        val ac = a.replace(" ", "")
        val bc = b.replace(" ", "")
        // Compact equality is weaker: different word boundaries can change meaning.
        return if (ac.length >= 6 && ac == bc) Match.COMPACT else Match.NONE
    }

    fun bestMatch(first: Iterable<String>, second: Iterable<String>): Match {
        val right = second.map(::normalize).filter(String::isNotEmpty).toSet()
        if (right.isEmpty()) return Match.NONE
        val compactRight = right.mapTo(hashSetOf()) { it.replace(" ", "") }
        var best = Match.NONE
        for (raw in first) {
            val title = normalize(raw)
            if (title in right) return Match.NORMALIZED
            if (best == Match.NONE) {
                val compact = title.replace(" ", "")
                if (compact.length >= 6 && compact in compactRight) best = Match.COMPACT
            }
        }
        return best
    }

    data class Similarity(val match: Match, val score: Double, val conflictingNumbers: Boolean)

    /** Fuzzy similarity is for ranking suggestions, never proof of identity. */
    fun similarity(first: String, second: String): Similarity {
        val a = normalize(first)
        val b = normalize(second)
        if (a.isEmpty() || b.isEmpty()) return Similarity(Match.NONE, 0.0, false)
        val numbersA = numberRegex.findAll(a).map { it.value }.toList()
        val numbersB = numberRegex.findAll(b).map { it.value }.toList()
        val conflicting = numbersA != numbersB
        if (conflicting) return Similarity(Match.NONE, 0.0, true)
        val match = compareNormalized(a, b)
        if (match == Match.NORMALIZED) return Similarity(match, 1.0, false)
        if (match == Match.COMPACT) return Similarity(match, 0.98, false)
        // Limit quadratic work and avoid fuzzy matching very short names.
        if (minOf(a.length, b.length) < 5 || maxOf(a.length, b.length) > 256) {
            return Similarity(Match.NONE, 0.0, false)
        }
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        for (i in a.indices) {
            current[0] = i + 1
            for (j in b.indices) {
                current[j + 1] = minOf(
                    current[j] + 1,
                    previous[j + 1] + 1,
                    previous[j] + if (a[i] == b[j]) 0 else 1,
                )
            }
            val completed = current
            current = previous
            previous = completed
        }
        val editScore = 1.0 - previous[b.length].toDouble() / maxOf(a.length, b.length)
        val tokensA = a.split(' ').toSet()
        val tokensB = b.split(' ').toSet()
        val overlap = tokensA.intersect(tokensB).size.toDouble() / tokensA.union(tokensB).size
        val score = (0.8 * editScore + 0.2 * overlap).coerceIn(0.0, 0.85)
        return Similarity(Match.NONE, score, false)
    }

    private val numberRegex = Regex("\\p{N}+")

    enum class CreatorMatch { UNKNOWN, MATCH, CONFLICT }

    private val creatorSeparators = Regex("[,;|/、，；\\n]+")
    private val unknownCreators = setOf("unknown", "none", "n a", "неизвестно", "неизвестен", "нет", "未详", "不明")

    private fun creatorKeys(raw: String?): Set<String> =
        raw.orEmpty().split(creatorSeparators)
            .map { normalize(it) }
            .filter { it.length >= 2 && it !in unknownCreators }
            .map { it.replace(" ", "") }
            .toSet()

    /** Different scripts or incomplete credits are not evidence of a conflict. */
    fun compareCreators(first: String?, second: String?): CreatorMatch {
        val a = creatorKeys(first)
        val b = creatorKeys(second)
        if (a.isEmpty() || b.isEmpty()) return CreatorMatch.UNKNOWN
        if (a.any { it in b }) return CreatorMatch.MATCH
        // Disagreement is only a caution signal, even within the same script:
        // sources may credit different contributors or transliterations.
        fun scripts(keys: Set<String>) = keys.flatMap { key ->
            key.map { Character.UnicodeScript.of(it.code) }
        }.filter { it != Character.UnicodeScript.COMMON && it != Character.UnicodeScript.INHERITED }.toSet()
        val sa = scripts(a)
        val sb = scripts(b)
        return if (sa.isNotEmpty() && sa == sb) CreatorMatch.CONFLICT else CreatorMatch.UNKNOWN
    }

    data class IdentityEvidence(
        val title: Similarity,
        val author: CreatorMatch,
        val artist: CreatorMatch,
    ) {
        // KMK -->
        val confirmed: Boolean
            get() = !hasCreatorConflict && !title.conflictingNumbers &&
                (title.match == Match.NORMALIZED || (title.match == Match.COMPACT && hasCreatorAgreement))
        // KMK <--
        val hasCreatorConflict: Boolean
            get() = author == CreatorMatch.CONFLICT || artist == CreatorMatch.CONFLICT
        val hasCreatorAgreement: Boolean
            get() = author == CreatorMatch.MATCH || artist == CreatorMatch.MATCH
    }

    fun identityEvidence(
        firstTitles: Iterable<String>,
        secondTitles: Iterable<String>,
        firstAuthor: String?,
        secondAuthor: String?,
        firstArtist: String?,
        secondArtist: String?,
    ): IdentityEvidence {
        val right = secondTitles.toList()
        var best = Similarity(Match.NONE, 0.0, false)
        for (a in firstTitles) {
            for (b in right) {
                val candidate = similarity(a, b)
                if (candidate.score > best.score) best = candidate
            }
        }
        return IdentityEvidence(best, compareCreators(firstAuthor, secondAuthor), compareCreators(firstArtist, secondArtist))
    }

    /** IDs are scoped to a catalog, never to a user's list entry. */
    data class CatalogId(val catalog: Long, val workId: Long)

    data class CatalogEvidence(val agreement: Boolean, val conflict: Boolean)

    fun compareCatalogIds(first: Set<CatalogId>, second: Set<CatalogId>): CatalogEvidence {
        val a = first.filter { it.catalog > 0L && it.workId > 0L }.groupBy { it.catalog }
        val b = second.filter { it.catalog > 0L && it.workId > 0L }.groupBy { it.catalog }
        val common = a.keys.intersect(b.keys)
        var agreement = false
        var conflict = false
        for (catalog in common) {
            val left = a.getValue(catalog).map { it.workId }.toSet()
            val right = b.getValue(catalog).map { it.workId }.toSet()
            // Multiple different links to one catalog are themselves ambiguous.
            if (left.size != 1 || right.size != 1 || left != right) {
                conflict = true
            } else {
                agreement = true
            }
        }
        return CatalogEvidence(agreement, conflict)
    }

    // KMK -->
    // A tabular "Alternative" field has its own list syntax. Keep commas inside ordinary titles.
    private val alternativeField = Regex("""^Alternative\s*[:：|]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val spacedMiddleDot = Regex("""\s+·\s+""")
    // KMK <--
    private val headerRegex = Regex(
        """^(?:альтернативн\p{L}*\s+названи\p{L}*|други\p{L}*\s+названи\p{L}*|синоним\p{L}*|alternative\s+(?:titles?|names?)|alt\.?\s+titles?|also\s+known\s+as|associated\s+names?|other\s+(?:names?|titles?)|original\s+titles?|оригинальн\p{L}*\s+названи\p{L}*|别名|又名|其他名称|其他名稱|原名|別名|原題|別タイトル|다른\s*제목|대체\s*제목|원제)\s*[:：\-]?\s*(.*)$""",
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

    fun extractAltTitles(description: String?): List<String> {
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
            // KMK -->
            val field = alternativeField.matchEntire(lines[i])?.groupValues?.get(1)
            if (field != null) {
                val entries = field.split(", ")
                // Treat comma-separated fragments as a multilingual list only with evidence of different scripts.
                val scripts = entries.mapNotNull { name -> name.firstOrNull { it.isLetter() }?.let { Character.UnicodeScript.of(it.code) } }
                if (entries.size >= 3 && scripts.distinct().size >= 2 && entries.all { it.length >= 3 }) {
                    rawChunks.addAll(entries)
                } else {
                    rawChunks.add(field)
                }
                i++
                continue
            }
            // KMK <--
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
                        // KMK -->
                        if (alternativeField.matches(nextLine)) break
                        // KMK <--
                        if (metaLineRegex.containsMatchIn(nextLine) || headerRegex.matches(nextLine)) break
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
            // KMK -->
            .flatMap { if ('·' in it) it.split(spacedMiddleDot) else listOf(it) }
            // KMK <--
            .flatMap { it.split('/', '|', ';', '•', '；', '｜') }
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
            .distinctBy { normalize(it) }
    }
}
