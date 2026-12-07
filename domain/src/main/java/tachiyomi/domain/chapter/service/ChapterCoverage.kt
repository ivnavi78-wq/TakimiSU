package tachiyomi.domain.chapter.service

/**
 * Read-only coverage plan. Callers must not transfer partial-page progress across
 * differently segmented chapters. Unknown or ambiguous mappings are not proof of reading.
 */
object ChapterCoverage {
    data class Item(val id: Long, val key: ChapterIdentity.Key, val read: Boolean)
    enum class Mode { EXACT, COMPLETE_PARTS, WHOLE_COVERS_PART }
    data class Evidence(val sourceIds: Set<Long>, val mode: Mode, val allRead: Boolean)

    fun resolve(target: Item, source: List<Item>, destination: List<Item>): Evidence? {
        val key = target.key
        if (key.number == null || key.kind == ChapterIdentity.Kind.UNKNOWN ||
            key.kind == ChapterIdentity.Kind.EXTRA
        ) return null
        fun sameNumber(item: Item): Boolean = item.key.number?.compareTo(key.number) == 0
        fun compatibleScope(item: Item): Boolean =
            item.key.season == key.season && item.key.volume == key.volume
        val candidates = source.filter { sameNumber(it) && compatibleScope(it) }
        val targetGroup = destination.filter { sameNumber(it) && compatibleScope(it) }
        // Missing scope markers alongside explicit markers may hide a numbering reset.
        fun uncertainScope(item: Item): Boolean = sameNumber(item) &&
            ((item.key.season != key.season && (item.key.season == null || key.season == null)) ||
                (item.key.volume != key.volume && (item.key.volume == null || key.volume == null)))
        if (source.any(::uncertainScope) || destination.any(::uncertainScope)) return null
        if (targetGroup.none { it.id == target.id }) return null
        val exact = candidates.filter { ChapterIdentity.compare(it.key, key) == ChapterIdentity.Match.EXACT }
        if (exact.isNotEmpty()) {
            return Evidence(exact.map { it.id }.toSet(), Mode.EXACT, exact.any { it.read })
        }

        val ordinary = candidates.filter { it.key.kind != ChapterIdentity.Kind.EXTRA }
        val targetOrdinary = targetGroup.filter { it.key.kind != ChapterIdentity.Kind.EXTRA }
        if (key.kind == ChapterIdentity.Kind.WHOLE) {
            if (targetOrdinary.any { it.key.kind != ChapterIdentity.Kind.WHOLE }) return null
            if (!ChapterIdentity.completeParts(key, ordinary.map { it.key })) return null
            val allRead = ordinary.groupBy { it.key.part }.values.all { versions -> versions.any { it.read } }
            return Evidence(ordinary.map { it.id }.toSet(), Mode.COMPLETE_PARTS, allRead)
        }
        if (key.kind == ChapterIdentity.Kind.PART) {
            val whole = ordinary.filter { it.key.kind == ChapterIdentity.Kind.WHOLE }
            if (whole.isEmpty() || whole.size != ordinary.size) return null
            if (!ChapterIdentity.completeParts(whole.first().key, targetOrdinary.map { it.key })) return null
            return Evidence(whole.map { it.id }.toSet(), Mode.WHOLE_COVERS_PART, whole.any { it.read })
        }
        return null
    }
}
