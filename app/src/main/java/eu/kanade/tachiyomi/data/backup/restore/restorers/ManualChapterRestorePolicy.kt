package eu.kanade.tachiyomi.data.backup.restore.restorers

import tachiyomi.domain.chapter.model.Chapter

/** Identical duplicate rows need no mutation. Preserve multiplicity and all user-owned state. */
internal object ManualChapterRestorePolicy {
    fun sameRows(incoming: List<Chapter>, local: List<Chapter>): Boolean {
        if (incoming.size != local.size) return false
        fun counts(chapters: List<Chapter>) = chapters.groupingBy {
            it.copy(
                id = 0L,
                mangaId = 0L,
                lastModifiedAt = 0L,
                chapterNumber = it.chapterNumber.toFloat().toDouble(),
                scanlator = it.scanlator?.ifBlank { null },
            )
        }.eachCount()
        return counts(incoming) == counts(local)
    }
}
