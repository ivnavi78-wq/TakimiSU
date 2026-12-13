package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate

/** Logical read/bookmark coverage is distinct from physical page alignment. */
object ChapterMigrationPlan {
    data class Match(
        val target: Chapter,
        val evidence: ChapterCoverage.Evidence?,
        val sourceChapters: List<Chapter>,
    ) {
        // KMK --> A number-only match has no exact evidence for timestamps or page coordinates.
        val sourceRead: Boolean get() = evidence?.allRead ?: sourceChapters.singleOrNull()?.read ?: false
        val read: Boolean get() = target.read || sourceRead
        // KMK <--
        val bookmark: Boolean get() = target.bookmark || sourceChapters.any { it.bookmark }
    }

    // KMK -->
    // Some catalogs label every chapter as volume 1. Only align that default with an
    // unlabelled series when both have one uninterrupted, unique run from chapter 1.
    // Keep bridges, duplicate merges and physical page bookmarks on strict identity.
    private fun defaultVolumeRun(items: List<ChapterCoverage.Item>): Boolean {
        if (items.isEmpty()) return false
        val volume = items.first().key.volume
        if (volume != null && volume != 1) return false
        val numbers = hashSetOf<Int>()
        for (item in items) {
            val key = item.key
            if (key.volume != volume || key.season != null || key.kind != ChapterIdentity.Kind.WHOLE) return false
            val number = key.number?.toPlainString()?.toIntOrNull() ?: return false
            if (number < 0 || !numbers.add(number)) return false
        }
        val last = numbers.size - if (0 in numbers) 1 else 0
        return last >= 3 && numbers.all { it <= last }
    }

    fun resolve(
        source: List<Chapter>,
        destination: List<Chapter>,
        alignDefaultVolume: Boolean = false,
        byNumber: Boolean = false,
    ): List<Match> {
        // KMK <--
        fun item(chapter: Chapter) = ChapterCoverage.Item(
            chapter.id,
            ChapterIdentity.identify(chapter.name, chapter.chapterNumber),
            chapter.read,
        )
        val oldById = source.associateBy { it.id }
        val newById = destination.associateBy { it.id }
        // KMK -->
        val original = source.map(::item)
        val targets = destination.map(::item)
        val align = alignDefaultVolume && original.firstOrNull()?.key?.volume != targets.firstOrNull()?.key?.volume &&
            defaultVolumeRun(original) && defaultVolumeRun(targets)
        fun alignVolume(item: ChapterCoverage.Item): ChapterCoverage.Item =
            if (align && item.key.volume == 1 && item.key.number?.signum() == 1) {
                item.copy(key = item.key.copy(volume = null))
            } else {
                item
            }
        val oldGroups = original.map(::alignVolume).groupBy { it.key.number }
        val normalized = targets.map(::alignVolume)
        val newGroups = normalized.groupBy { it.key.number }
        return destination.mapIndexed { index, chapter ->
            val target = normalized[index]
            // KMK <--
            val old = oldGroups[target.key.number].orEmpty()
            val new = newGroups[target.key.number].orEmpty()
            val evidence = if (old.any { it.key.kind == ChapterIdentity.Kind.UNKNOWN } ||
                new.any { it.key.kind == ChapterIdentity.Kind.UNKNOWN }
            ) {
                null
            } else {
                ChapterCoverage.resolve(target, old, new)?.let { result ->
                    when (result.mode) {
                        ChapterCoverage.Mode.EXACT -> result
                        ChapterCoverage.Mode.COMPLETE_PARTS -> {
                            // Never assemble a complete read from unrelated translations.
                            val candidates = old.filter { it.id in result.sourceIds }
                            val complete = candidates.groupBy { oldById[it.id]?.scanlator }.values
                                .mapNotNull { group ->
                                    ChapterCoverage.resolve(target, group, new)
                                        ?.takeIf { it.mode == ChapterCoverage.Mode.COMPLETE_PARTS }
                                }
                            if (complete.isEmpty()) {
                                null
                            } else {
                                result.copy(
                                    sourceIds = complete.flatMap { it.sourceIds }.toSet(),
                                    allRead = complete.any { it.allRead },
                                )
                            }
                        }
                        ChapterCoverage.Mode.WHOLE_COVERS_PART -> {
                            val sameTranslation = new.filter {
                                newById[it.id]?.scanlator == chapter.scanlator
                            }
                            ChapterCoverage.resolve(target, old, sameTranslation)
                                ?.takeIf { it.mode == ChapterCoverage.Mode.WHOLE_COVERS_PART }
                        }
                    }
                }
            }
            // KMK --> Never infer a range or choose between repeated numbers or two different named volumes.
            val numeric = if (byNumber && evidence == null && old.size == 1 && new.size == 1) {
                val left = old.single().key
                val right = target.key
                oldById[old.single().id]?.takeIf {
                    left.number?.signum() == 1 && left.number == right.number &&
                        left.kind == right.kind && (left.kind == ChapterIdentity.Kind.WHOLE || left.kind == ChapterIdentity.Kind.FRACTION) &&
                        left.season == right.season && (left.volume == null || right.volume == null)
                }
            } else {
                null
            }
            Match(chapter, evidence, numeric?.let(::listOf) ?: evidence?.sourceIds.orEmpty().mapNotNull(oldById::get))
            // KMK <--
        }
    }

    /** Conservative check before removing the original library entry.
     * A reverse plan ensures that a whole chapter is not considered covered by
     * a single destination fragment. Physical offsets require exact alignment.
     */
    // KMK -->
    fun uncoveredProgress(
        source: List<Chapter>,
        destination: List<Chapter>,
        sameSource: Boolean,
        alignDefaultVolume: Boolean = false,
    ): Set<Long> {
        val forward = resolve(source, destination, alignDefaultVolume)
        val projected = forward.map { match ->
            match.target.copy(
                read = match.read,
                bookmark = match.bookmark,
                lastPageRead = maxOf(match.target.lastPageRead, pagePositionSource(match, sameSource)?.lastPageRead ?: 0L),
            )
        }
        val reverse = resolve(projected, source, alignDefaultVolume).associateBy { it.target.id }
        // KMK <--
        return source.filter { chapter ->
            val evidence = reverse[chapter.id]
            val logicalRead = !chapter.read || evidence?.evidence?.allRead == true
            val bookmark = !chapter.bookmark || evidence?.sourceChapters?.any { it.bookmark } == true
            val physical = chapter.lastPageRead <= 0L ||
                (chapter.read && logicalRead) ||
                forward.any { match ->
                    pagePositionSource(match, sameSource)?.id == chapter.id
                }
            !logicalRead || !bookmark || !physical
        }.map { it.id }.toSet()
    }

    // KMK -->
    /** One anonymous bucket per blocked row. Only called for a refused move with diagnostics enabled. */
    fun conflictCounts(source: List<Chapter>, destination: List<Chapter>, uncovered: Set<Long>): Map<String, Int> {
        if (uncovered.isEmpty()) return emptyMap()
        val byNumber = destination.map { ChapterIdentity.identify(it.name, it.chapterNumber) }.groupBy { it.number }
        return source.asSequence().filter { it.id in uncovered }.groupingBy { chapter ->
            if (!chapter.read && chapter.lastPageRead > 0L) return@groupingBy "unfinished_page"
            val key = ChapterIdentity.identify(chapter.name, chapter.chapterNumber)
            val matches = byNumber[key.number].orEmpty()
            when {
                key.number == null || key.kind == ChapterIdentity.Kind.UNKNOWN -> "unknown_identity"
                matches.isEmpty() -> "missing_number"
                matches.any { it.kind == ChapterIdentity.Kind.UNKNOWN } -> "unknown_identity"
                matches.none { it.season == key.season } -> "season_mismatch"
                matches.none { it.season == key.season && it.volume == key.volume } -> "volume_mismatch"
                key.kind == ChapterIdentity.Kind.PART || matches.any { it.kind == ChapterIdentity.Kind.PART } -> "split_chapter"
                key.kind == ChapterIdentity.Kind.EXTRA -> "extra_chapter"
                else -> "other_chapter"
            }
        }.eachCount()
    }
    // KMK <--

    /** Check actual destination state, without projecting writes that may not have happened. */
    // KMK -->
    fun uncoveredPersistedProgress(
        source: List<Chapter>,
        destination: List<Chapter>,
        sameSource: Boolean,
        alignDefaultVolume: Boolean = false,
    ): Set<Long> {
        val reverse = resolve(destination, source, alignDefaultVolume).associateBy { it.target.id }
        // KMK <--
        return source.filter { chapter ->
            val match = reverse[chapter.id]
            val logicalRead = !chapter.read || match?.evidence?.allRead == true
            val bookmark = !chapter.bookmark || match?.sourceChapters?.any { it.bookmark } == true
            val physical = chapter.lastPageRead <= 0L || (chapter.read && logicalRead) ||
                (match?.let { pagePositionSource(it, sameSource) }?.lastPageRead ?: 0L) >= chapter.lastPageRead
            !logicalRead || !bookmark || !physical
        }.map { it.id }.toSet()
    }

    /** Only write fields that actually advance the destination snapshot. */
    fun progressUpdate(previous: Chapter, expected: Chapter, copyDateFetch: Boolean = false): ChapterUpdate? {
        require(previous.id == expected.id)
        return ChapterUpdate(
            id = previous.id,
            read = true.takeIf { expected.read && !previous.read },
            bookmark = true.takeIf { expected.bookmark && !previous.bookmark },
            lastPageRead = expected.lastPageRead.takeIf { it > previous.lastPageRead },
            dateFetch = expected.dateFetch.takeIf { copyDateFetch && it != previous.dateFetch },
        ).takeIf { it.read != null || it.bookmark != null || it.lastPageRead != null || it.dateFetch != null }
    }

    // The same source and unchanged chapter URL are necessary for reusing page offsets.
    fun pagePositionSource(match: Match, sameSource: Boolean): Chapter? {
        if (!sameSource || match.evidence?.mode != ChapterCoverage.Mode.EXACT) return null
        val target = match.target
        return match.sourceChapters.singleOrNull {
            it.url.isNotBlank() && it.url == target.url && it.scanlator == target.scanlator
        }
    }
}
