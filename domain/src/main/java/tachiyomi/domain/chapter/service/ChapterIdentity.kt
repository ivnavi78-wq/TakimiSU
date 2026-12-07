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

    fun identify(name: String, number: Double): Key {
        val text = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
        fun marker(regex: Regex): Int? = regex.find(text)?.groupValues?.get(1)?.toIntOrNull()
        val explicitNumber = namedNumber.find(text)?.groupValues?.get(1)
            ?.replace(',', '.')?.toBigDecimalOrNull()?.stripTrailingZeros()
        val parsed = number.takeIf { it.isFinite() && it >= 0.0 }
            ?.let { BigDecimal.valueOf(it).stripTrailingZeros() }
        val partMatch = partPattern.find(text)
        val part = partMatch?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }
        val total = partMatch?.groupValues?.get(2)?.toIntOrNull()?.takeIf { it > 0 }
        val base = if (part != null && explicitNumber != null) explicitNumber else parsed
        val kind = when {
            extraPattern.containsMatchIn(text) -> Kind.EXTRA
            base == null -> Kind.UNKNOWN
            partMatch != null && (part == null || (total != null && part > total)) -> Kind.UNKNOWN
            part != null -> Kind.PART
            base.scale() > 0 -> Kind.FRACTION
            else -> Kind.WHOLE
        }
        return Key(base, marker(seasonPattern), marker(volumePattern), part, total, kind)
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
            }) return false
        return parts.mapNotNull { it.part }.toSet().size == total
    }
}
