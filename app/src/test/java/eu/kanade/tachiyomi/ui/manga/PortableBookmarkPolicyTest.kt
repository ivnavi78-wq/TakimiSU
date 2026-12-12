package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class PortableBookmarkPolicyTest {
    private val bookmark = PortablePageBookmark(7, "/series", "/chapter", 10.0, "Chapter 10", 5)
    private val chapter = Chapter.create().copy(id = 20, mangaId = 10, url = "/chapter", name = "Chapter 10", chapterNumber = 10.0)

    // KMK -->
    @Test
    fun `new snapshots verify the team without treating local edits as new releases`() {
        val team = chapter.copy(scanlator = "Team", version = 9)
        val index = PortableBookmarkPolicy.index(10, listOf(team))
        check(index.resolve(bookmark) == team)
        check(index.resolve(bookmark.copy(chapterScanlator = "Team")) == team)
        check(index.resolve(bookmark.copy(chapterScanlator = "")) == null)
        check(index.resolve(bookmark.copy(chapterScanlator = "Other")) == null)
        check(PortableBookmarkPolicy.resolve(bookmark.copy(chapterScanlator = ""), 10, listOf(chapter)) == chapter)
    }
    // KMK <--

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
    fun `reusable index never accepts third duplicate or unrelated owner`() {
        val other = chapter.copy(id = 30, url = "/other")
        val index = PortableBookmarkPolicy.index(
            10,
            listOf(
                chapter,
                chapter.copy(id = 21),
                chapter.copy(id = 22),
                other,
                other.copy(id = 31, mangaId = 11),
            ),
        )
        check(index.resolve(bookmark) == null)
        check(index.resolve(bookmark.copy(chapterUrl = "/other")) == other)
        check(index.resolve(bookmark.copy(chapterUrl = "/other", pageIndex = -1)) == null)
    }

    @Test
    fun `ambiguous urls and wrong manga cannot resolve`() {
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter, chapter.copy(id = 21))) == null)
        check(PortableBookmarkPolicy.resolve(bookmark, 10, listOf(chapter.copy(mangaId = 11))) == null)
        check(PortableBookmarkPolicy.resolve(bookmark.copy(pageIndex = -1), 10, listOf(chapter)) == null)
    }
}
