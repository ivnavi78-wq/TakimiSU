package tachiyomi.domain.chapter.service

import java.math.BigDecimal
import java.math.RoundingMode

/** Discovery hints only. Never evidence for automatic read flags or bridge reconciliation. */
object ChapterSplitHints {
    data class Hint(val wholeId: Long, val candidateIds: Set<Long>, val supportingNeighbors: Int)

    fun infer(
        whole: ChapterCoverage.Item,
        splitList: List<ChapterCoverage.Item>,
        wholeList: List<ChapterCoverage.Item>,
    ): Hint? {
        val key = whole.key
        val base = key.number ?: return null
        if (key.kind != ChapterIdentity.Kind.WHOLE || base.scale() > 0) return null
        fun sameScope(item: ChapterCoverage.Item): Boolean =
            item.key.season == key.season && item.key.volume == key.volume
        fun group(list: List<ChapterCoverage.Item>, number: BigDecimal) = list.filter {
            sameScope(it) && it.key.number?.setScale(0, RoundingMode.FLOOR)?.compareTo(number) == 0
        }
        fun fractions(number: BigDecimal): List<ChapterCoverage.Item>? {
            val entries = group(splitList, number)
            if (entries.isEmpty() || entries.any { it.key.kind != ChapterIdentity.Kind.FRACTION }) return null
            val offsets = entries.mapNotNull { it.key.number?.subtract(number)?.stripTrailingZeros() }
                .distinct().sorted()
            if (offsets.size !in 2..9) return null
            if (offsets != (1..offsets.size).map { BigDecimal.valueOf(it.toLong(), 1) }) return null
            return entries
        }
        fun wholeOnly(number: BigDecimal): Boolean {
            val entries = group(wholeList, number)
            return entries.isNotEmpty() && entries.all { it.key.kind == ChapterIdentity.Kind.WHOLE }
        }
        if (!wholeOnly(base) || wholeList.none { it.id == whole.id && it.key == key }) return null
        val target = fractions(base) ?: return null
        val count = target.map { it.key.number }.distinct().size
        // Require corroboration on both sides; a trailing group might still be incomplete.
        val neighbors = listOf(base.subtract(BigDecimal.ONE), base.add(BigDecimal.ONE))
        if (neighbors.any { !wholeOnly(it) || fractions(it)?.map { item -> item.key.number }?.distinct()?.size != count }) return null
        // Scope labels missing on either side may conceal a season/volume reset.
        if ((splitList + wholeList).any {
                val n = it.key.number?.setScale(0, RoundingMode.FLOOR)
                n != null && neighbors.plus(base).any { b -> b.compareTo(n) == 0 } &&
                    (
                        (it.key.season != key.season && (it.key.season == null || key.season == null)) ||
                            (it.key.volume != key.volume && (it.key.volume == null || key.volume == null))
                        )
            }
        ) {
            return null
        }
        return Hint(whole.id, target.map { it.id }.toSet(), neighbors.size)
    }
}
