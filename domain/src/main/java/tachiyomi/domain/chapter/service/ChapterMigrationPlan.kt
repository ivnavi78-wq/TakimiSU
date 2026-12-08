package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter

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
                            if (complete.isEmpty()) null else result.copy(
                                sourceIds = complete.flatMap { it.sourceIds }.toSet(),
                                allRead = complete.any { it.allRead },
                            )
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

    // The same source and unchanged chapter URL are necessary for reusing page offsets.
    fun pagePositionSource(match: Match, sameSource: Boolean): Chapter? {
        if (!sameSource || match.evidence?.mode != ChapterCoverage.Mode.EXACT) return null
        val target = match.target
        return match.sourceChapters.singleOrNull {
            it.url.isNotBlank() && it.url == target.url && it.scanlator == target.scanlator
        }
    }
}
