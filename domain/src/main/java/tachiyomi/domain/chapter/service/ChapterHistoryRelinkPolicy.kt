package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter

/** Conservative, same-title, one-to-one release matching for reading history only. */
object ChapterHistoryRelinkPolicy {
    private data class Release(
        val mangaId: Long,
        val name: String,
        val number: Double,
        val scanlator: String?,
        val upload: Long,
    )

    private fun key(chapter: Chapter): Release? =
        if (chapter.name.isNotBlank() && chapter.chapterNumber.isFinite() &&
            chapter.chapterNumber >= 0.0 && chapter.dateUpload > 0L && chapter.url.isNotBlank()
        ) {
            Release(chapter.mangaId, chapter.name, chapter.chapterNumber, chapter.scanlator, chapter.dateUpload)
        } else {
            null
        }

    fun resolve(
        before: List<Chapter>,
        after: List<Chapter>,
        removedIds: Set<Long>,
        insertedIds: Set<Long>,
    ): Map<Long, Long> {
        val oldGroups = before.groupBy(::key)
        val newGroups = after.groupBy(::key)
        val oldUrls = before.groupingBy { it.mangaId to it.url }.eachCount()
        val newUrls = after.groupingBy { it.mangaId to it.url }.eachCount()
        return buildMap {
            for ((release, rows) in oldGroups) {
                if (release == null) continue
                val old = rows.singleOrNull() ?: continue
                val next = newGroups[release]?.singleOrNull() ?: continue
                if (old.id in removedIds && next.id in insertedIds &&
                    old.id > 0 && next.id > 0 && old.id != next.id && old.url != next.url &&
                    oldUrls[old.mangaId to old.url] == 1 && newUrls[next.mangaId to next.url] == 1
                ) {
                    put(old.id, next.id)
                }
            }
        }
    }
}
