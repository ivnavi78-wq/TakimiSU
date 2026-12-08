package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class PortableBookmarkPolicyTest {
    private val bookmark = PortablePageBookmark(7, "/series", "/chapter", 10.0, "Chapter 10", 5)
    private val chapter = Chapter.create().copy(id = 20, mangaId = 10, url = "/chapter", name = "Chapter 10", chapterNumber = 10.0)

    @Test
    fun `unique exact chapter url resolves physical bookmark`() {
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter)) == chapter)
    }

    @Test
    fun `number and title alone cannot establish physical page identity`() {
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter.copy(url = "/other"))) == null)
        check(PortableBookmarkPolicy.resolve(bookmark.copy(chapterUrl = ""), 10, listOf(chapter)) == null)
    }

    @Test
    fun `ambiguous urls and wrong manga cannot resolve`() {
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter, chapter.copy(id = 21))) == null)
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter.copy(mangaId = 11))) == null)
        check(PortableBookmarkPolicy.resolve(bookmark.copy(pageIndex = -1), 10, listOf(chapter)) == null)
    }
}
