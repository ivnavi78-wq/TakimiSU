package tachiyomi.domain.chapter.service

import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale

/** Conservative identity: a decimal alone does not establish a split chapter. */
object ChapterIdentity {
    enum class Kind { WHOLE, FRACTION, PART, EXTRA, UNKNOWN }
    enum class Match { EXACT, POSSIBLE, DIFFERENT }
    data class Key(
        val number: BigDecimal?,
        val season: Int?,
        val volume: Int?,
        val part: Int?,
        val totalParts: Int?,
        val kind: Kind,
    )

    private val seasonPattern = Regex("""(?:(?<![\p{L}\p{N}])season|(?<![\p{L}\p{N}])сезон)\s*[:.]?\s*(\d+)""")
    private val volumePattern = Regex("""(?:(?<![\p{L}\p{N}])volume|(?<![\p{L}\p{N}])vol\.?|(?<![\p{L}\p{N}])том)\s*[:.]?\s*(\d+)""")
    private val partPattern = Regex("""(?:(?<![\p{L}\p{N}])part|(?<![\p{L}\p{N}])часть)\s*[:.]?\s*(\d+)(?:\s*(?:of|из|/)\s*(\d+))?""")
    private val extraPattern = Regex("""(?<![\p{L}\p{N}])(?:extra|bonus|omake|special|экстра|бонус|спецвыпуск)(?![\p{L}\p{N}])""")
    private val namedNumber = Regex("""(?:(?<![\p{L}\p{N}])chapter|(?<![\p{L}\p{N}])ch\.?|(?<![\p{L}\p{N}])глава|(?<![\p{L}\p{N}])гл\.?)\s*[:#]?\s*(\d+(?:[.,]\d+)?)""")

    private val asianChapter = Regex("""(?:第\s*)?(\d+(?:[.,]\d+)?)\s*(?:話|话|回|章|화|회)(?!\p{N})""")
    private val asianSeason = Regex("""(?:第\s*(\d+)\s*(?:季|期)|시즌\s*(\d+)|シーズン\s*(\d+))""")
    private val asianVolume = Regex("""(?:第\s*)?(\d+)\s*(?:巻|卷|권)(?!\p{N})""")
    private val asianPart = Regex("""(?:パート|파트|部分)\s*(\d+)(?:\s*/\s*(\d+))?""")
    private val asianExtra = Regex("""番外編|番外篇|番外|おまけ|特別編|特别篇|외전|특별편|번외""")

    private fun numbers(pattern: Regex, text: String): List<Int> =
        pattern.findAll(text).flatMap { match ->
            match.groupValues.drop(1).mapNotNull { it.toIntOrNull() }.asSequence()
        }.distinct().toList()

    fun identify(name: String, number: Double): Key {
        val text = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        val seasons = (numbers(seasonPattern, text) + numbers(asianSeason, text)).distinct()
        val volumes = (numbers(volumePattern, text) + numbers(asianVolume, text)).distinct()
        val chapterNumbers = (namedNumber.findAll(text) + asianChapter.findAll(text))
            .mapNotNull { it.groupValues[1].replace(',', '.').toBigDecimalOrNull()?.stripTrailingZeros() }
            .distinct().toList()
        val explicitNumber = chapterNumbers.singleOrNull()
        val parsed = number.takeIf { it.isFinite() && it >= 0.0 }
            ?.let { BigDecimal.valueOf(it).stripTrailingZeros() }
        val partMatches = (partPattern.findAll(text) + asianPart.findAll(text)).toList()
        val partMatch = partMatches.firstOrNull()
        val part = partMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val total = partMatch?.groupValues?.get(2)?.toIntOrNull()?.takeIf { it > 0 }
        // KMK -->
        val base = explicitNumber ?: parsed
        val malformedTotal = partMatch != null && partMatch.groupValues[2].isNotEmpty() && total == null
        // KMK <--
        val conflicting = seasons.size > 1 || volumes.size > 1 || chapterNumbers.size > 1 ||
            partMatches.map { it.groupValues.drop(1) }.distinct().size > 1 ||
            (
                part == null && parsed != null && explicitNumber != null &&
                    parsed.compareTo(explicitNumber) != 0
                )
        val kind = when {
            conflicting -> Kind.UNKNOWN
            extraPattern.containsMatchIn(text) || asianExtra.containsMatchIn(text) -> Kind.EXTRA
            base == null -> Kind.UNKNOWN
            partMatch != null && (part == null || malformedTotal || (total != null && part > total)) -> Kind.UNKNOWN
            part != null -> Kind.PART
            base.scale() > 0 -> Kind.FRACTION
            else -> Kind.WHOLE
        }
        return Key(base, seasons.singleOrNull(), volumes.singleOrNull(), part, total, kind)
    }

    fun compare(a: Key, b: Key): Match {
        if (a.number == null || b.number == null || a.kind == Kind.UNKNOWN || b.kind == Kind.UNKNOWN) return Match.POSSIBLE
        if (a.season != null && b.season != null && a.season != b.season) return Match.DIFFERENT
        if (a.volume != null && b.volume != null && a.volume != b.volume) return Match.DIFFERENT
        if ((a.kind == Kind.EXTRA) != (b.kind == Kind.EXTRA)) return Match.DIFFERENT
        if (a.number.compareTo(b.number) != 0) return Match.DIFFERENT
        if (a.season != b.season || a.volume != b.volume || a.kind != b.kind) return Match.POSSIBLE
        if (a.kind == Kind.EXTRA) return Match.POSSIBLE
        if (a.part != b.part) return Match.DIFFERENT
        if (a.totalParts != b.totalParts) return Match.POSSIBLE
        return Match.EXACT
    }

    /** All explicitly numbered parts must exist and agree on their total. */
    fun completeParts(whole: Key, parts: List<Key>): Boolean {
        if (whole.kind != Kind.WHOLE || whole.number == null || parts.isEmpty()) return false
        val total = parts.first().totalParts ?: return false
        if (total !in 1..1000) return false
        if (parts.any {
                it.kind != Kind.PART || it.number != whole.number ||
                    it.season != whole.season || it.volume != whole.volume ||
                    it.totalParts != total || it.part == null || it.part !in 1..total
            }
        ) {
            return false
        }
        return parts.mapNotNull { it.part }.toSet().size == total
    }
}
