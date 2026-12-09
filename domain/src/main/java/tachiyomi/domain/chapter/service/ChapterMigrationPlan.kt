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
        val read: Boolean get() = target.read || evidence?.allRead == true
        val bookmark: Boolean get() = target.bookmark || sourceChapters.any { it.bookmark }
    }

    fun resolve(source: List<Chapter>, destination: List<Chapter>): List<Match> {
        fun item(chapter: Chapter) = ChapterCoverage.Item(
            chapter.id,
            ChapterIdentity.identify(chapter.name, chapter.chapterNumber),
            chapter.read,
        )
        val oldById = source.associateBy { it.id }
        val newById = destination.associateBy { it.id }
        val oldGroups = source.map(::item).groupBy { it.key.number }
        val newGroups = destination.map(::item).groupBy { it.key.number }
        return destination.map { chapter ->
            val target = item(chapter)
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
            Match(chapter, evidence, evidence?.sourceIds.orEmpty().mapNotNull(oldById::get))
        }
    }

    /** Conservative check before removing the original library entry.
     * A reverse plan ensures that a whole chapter is not considered covered by
     * a single destination fragment. Physical offsets require exact alignment.
     */
    fun uncoveredProgress(source: List<Chapter>, destination: List<Chapter>, sameSource: Boolean): Set<Long> {
        val forward = resolve(source, destination)
        val projected = forward.map { match ->
            match.target.copy(
                read = match.read,
                bookmark = match.bookmark,
                lastPageRead = maxOf(match.target.lastPageRead, pagePositionSource(match, sameSource)?.lastPageRead ?: 0L),
            )
        }
        val reverse = resolve(projected, source).associateBy { it.target.id }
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

    /** Check actual destination state, without projecting writes that may not have happened. */
    fun uncoveredPersistedProgress(source: List<Chapter>, destination: List<Chapter>, sameSource: Boolean): Set<Long> {
        val reverse = resolve(destination, source).associateBy { it.target.id }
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
