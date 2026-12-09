package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter

/**
 * Logical groups for counting/coverage, not database deduplication.
 * Pass chapters of a single manga only. Keep every URL, scanlator and chapter ID.
 */
object ChapterVariants {
    data class Group(val key: ChapterIdentity.Key?, val versions: List<Chapter>) {
        val isRead: Boolean get() = versions.any { it.read }
        val hasBookmark: Boolean get() = versions.any { it.bookmark }
    }

    fun group(chapters: List<Chapter>): List<Group> {
        require(chapters.map { it.mangaId }.distinct().size <= 1)
        val keys = chapters.distinctBy { it.id }.map { chapter ->
            ChapterIdentity.identify(chapter.name, chapter.chapterNumber) to chapter
        }
        val ambiguous = keys.groupBy { it.first.number }.filterValues { entries ->
            entries.any { (key, _) -> key.kind == ChapterIdentity.Kind.UNKNOWN } ||
                entries.any { (a, _) ->
                    entries.any { (b, _) ->
                        a.kind != ChapterIdentity.Kind.EXTRA && b.kind != ChapterIdentity.Kind.EXTRA &&
                            (
                                (a.season != b.season && (a.season == null || b.season == null)) ||
                                    (a.volume != b.volume && (a.volume == null || b.volume == null))
                                )
                    }
                }
        }.keys
        val grouped = linkedMapOf<ChapterIdentity.Key, MutableList<Chapter>>()
        val separate = mutableListOf<Group>()
        for ((key, chapter) in keys) {
            if (key.number == null || key.number in ambiguous ||
                key.kind == ChapterIdentity.Kind.UNKNOWN || key.kind == ChapterIdentity.Kind.EXTRA
            ) {
                separate += Group(null, listOf(chapter))
            } else {
                grouped.getOrPut(key) { mutableListOf() }.add(chapter)
            }
        }
        return grouped.map { (key, versions) -> Group(key, versions.toList()) } + separate
    }

    /** Page offsets are meaningful only in the same stored chapter, never across translations. */
    fun canReusePagePosition(from: Chapter, to: Chapter): Boolean =
        from.id > 0 && from.id == to.id && from.mangaId == to.mangaId &&
            from.url.isNotBlank() && from.url == to.url && from.scanlator == to.scanlator
}
