package eu.kanade.tachiyomi.ui.manga

import tachiyomi.domain.chapter.model.Chapter

/** Physical page positions must not be guessed from a logical chapter number or title. */
internal object PortableBookmarkPolicy {
    fun resolve(bookmark: PortablePageBookmark, mangaId: Long, chapters: List<Chapter>): Chapter? {
        if (mangaId <= 0L || bookmark.chapterUrl.isBlank() || bookmark.pageIndex < 0) return null
        return chapters.singleOrNull {
            it.id > 0L && it.mangaId == mangaId && it.url == bookmark.chapterUrl
        }
    }
}
