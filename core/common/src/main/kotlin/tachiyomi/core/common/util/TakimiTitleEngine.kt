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

    private val seasonBeforeLabel = Regex("""(?<![\p{L}\p{N}])(\d+)(?:-?[йя]|st|nd|rd|th)?\s+(?:сезон|season)\b""")

    fun editionTags(raw: String): Set<String> {
        val text = Normalizer.normalize(raw, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        return buildSet {
            for ((tag, marker) in editionMarkers) if (marker.containsMatchIn(text)) add(tag)
            for (match in season.findAll(text) + seasonBeforeLabel.findAll(text)) {
                val digits = match.groupValues.drop(1).first { it.isNotEmpty() }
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

    // KMK -->
    private val installment = Regex("""(?:^|\s)(\d+)$""")

    fun differentInstallments(first: String, second: String): Boolean {
        val a = normalize(first)
        val b = normalize(second)
        val left = installment.find(a)
        val right = installment.find(b)
        if (left == null && right == null) return false
        return a.removeSuffix(left?.value.orEmpty()) == b.removeSuffix(right?.value.orEmpty()) &&
            left?.groupValues?.get(1) != right?.groupValues?.get(1)
    }
    // KMK <--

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
    private val headerRegex = Regex(
        """^(?:альтернативн\p{L}*\s+названи\p{L}*|альт\.?\s*названи\p{L}*|други\p{L}*\s+(?:названи|наименовани)\p{L}*|синонимы?|alternative\s+(?:titles?|names?)|alt\.?\s+(?:titles?|names?)|also\s+known\s+as|associated\s+names?|other\s+(?:names?|titles?)|original\s+titles?|оригинальн\p{L}*\s+названи\p{L}*|别名|又名|其他名称|其他名稱|原名|別名|原題|別タイトル|다른\s*제목|대체\s*제목|원제)\s*(?:[:：|–—-]\s*(.*))?$""",
        RegexOption.IGNORE_CASE,
    )
    private val metaLineRegex = Regex(
        """^(?:original|translated|publication|updated|status|statistics|score|rating|votes|follows|reviews|comments|chapters|description|synopsis|summary|external\s+links?|uploaders?|authors?|artists?|genres?|tags?|year|type|serialization|publisher|source|статус|авторы?|художники?|жанры?|теги|год(?:\s+выпуска)?|перевод(?:чики?)?|издатель|описание|синопсис|сюжет|ссылки|главы?|тип|рейтинг|формат|возрастное\s+ограничение|примечание|команды?)(?:\s*[:：|–—-]|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val lineBreak = Regex("""(?i)<br\s*/?>|</?(?:p|div|li)\b[^>]*>""")
    private val formatting = Regex("""(?i)</?(?:b|strong|i|em|u)>|\[/?(?:b|i|u)]""")
    private val aliasSeparator = Regex("""\s+[/／·]\s+|[|;•；｜]""")
    private val columnComma = Regex("""[,，]\s*""")
    private val link = Regex("""(?i)(?:https?://|www\.)\S+""")

    /** Only alternate-name fields can supply aliases. The synopsis and credits never identify a work. */
    private fun splitAliases(raw: String): List<String> {
        val entries = link.replace(raw, "").split(aliasSeparator)
        return entries.flatMap { entry ->
            val names = entry.split(columnComma)
            val scripts = names.mapNotNull { name ->
                name.firstOrNull { it.isLetter() }?.let { Character.UnicodeScript.of(it.code) }
            }
            if (names.size >= 3 && scripts.distinct().size >= 2 && names.all { it.trim().length >= 3 }) {
                names
            } else {
                listOf(entry)
            }
        }
    }

    /** Composite display headings are only hints for the duplicate review, never migration proof. */
    fun displayAliases(raw: String): List<String> {
        if ('/' !in raw && '／' !in raw && '|' !in raw && '｜' !in raw) return emptyList()
        val parts = raw.split(aliasSeparator).map { it.trim() }
        return parts.takeIf { it.size > 1 && it.all { part -> part.length >= 3 } }.orEmpty()
    }
    // KMK <--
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
        // KMK -->
        val text = description.replace(lineBreak, "\n").replace(formatting, "")
            .replace("&nbsp;", " ").replace('\u00a0', ' ').replace("&amp;", "&")
        val rawChunks = mutableListOf<String>()
        var inBlock = false
        var collected = 0
        var bullets = false
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            val field = alternativeField.matchEntire(line) ?: headerRegex.matchEntire(line)
            if (field != null) {
                val inline = field.groupValues[1].trim()
                if (inline.isNotEmpty()) rawChunks.add(inline)
                inBlock = inline.isEmpty()
                collected = 0
                bullets = false
                continue
            }
            if (!inBlock) continue
            if (line.isBlank() && collected == 0) continue
            val bullet = bulletStartRegex.containsMatchIn(line) || line.endsWith("•")
            val entry = line.replace(bulletStartRegex, "").trim()
            if (entry.isBlank() || metaLineRegex.containsMatchIn(entry) || link.containsMatchIn(entry) ||
                '★' in entry || '☆' in entry || (bullets && !bullet) || collected >= 40 ||
                (!bullet && (collected >= 4 || entry.endsWith('.') || (entry.length > 140 && !aliasSeparator.containsMatchIn(entry))))
            ) {
                inBlock = false
                continue
            }
            rawChunks.add(entry)
            bullets = bullet
            collected++
        }

        return rawChunks
            .flatMap(::splitAliases)
            // KMK <--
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
                    // KMK -->
                    '★' !in part && '☆' !in part && normalize(part).isNotEmpty() &&
                    low !in ALT_STOP_WORDS
                // KMK <--
            }
            .distinctBy { normalize(it) }
    }
}
