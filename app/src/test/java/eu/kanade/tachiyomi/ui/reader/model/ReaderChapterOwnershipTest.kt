package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import kotlinx.coroutines.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ReaderChapterOwnershipTest {
    private class FixtureLoader : PageLoader() {
        override var isLocal = true
        override suspend fun getPages(): List<ReaderPage> = emptyList()
        var recycleCount = 0
        override fun recycle() {
            recycleCount++
            super.recycle()
        }
    }

    @Test
    fun `retiring during creation rejects late loader attachment`() {
        val chapter = ReaderChapter(Chapter.create())
        chapter.ref()
        val attempt = requireNotNull(chapter.beginLoad())
        chapter.unref()
        assertFalse(chapter.attachLoader(attempt, FixtureLoader()))
        assertSame(ReaderChapter.State.Wait, chapter.state)
        assertNull(chapter.pageLoader)
    }

    @Test
    fun `retiring during initialization rejects stale result and leaves cleanup to owner`() {
        val chapter = ReaderChapter(Chapter.create())
        chapter.ref()
        val attempt = requireNotNull(chapter.beginLoad())
        val loader = FixtureLoader()
        assertTrue(chapter.attachLoader(attempt, loader))
        chapter.unref()
        assertEquals(0, loader.recycleCount)
        assertFalse(chapter.finishLoad(attempt, loader, emptyList(), 10))
        chapter.failLoad(attempt, IllegalStateException("Late failure"))
        assertSame(ReaderChapter.State.Wait, chapter.state)
        assertNull(chapter.pageLoader)
        assertEquals(0, chapter.requestedPage)
    }

    @Test
    fun `cancellation resets current attempt but cannot reset a later one`() {
        val chapter = ReaderChapter(Chapter.create())
        val first = requireNotNull(chapter.beginLoad())
        chapter.failLoad(first, CancellationException("Fixture"))
        assertSame(ReaderChapter.State.Wait, chapter.state)
        val second = requireNotNull(chapter.beginLoad())
        chapter.failLoad(first, IllegalStateException("Stale"))
        assertSame(ReaderChapter.State.Loading, chapter.state)
        val loader = FixtureLoader()
        assertTrue(chapter.attachLoader(second, loader))
        assertTrue(chapter.finishLoad(second, loader, emptyList(), 4))
        assertEquals(4, chapter.requestedPage)
        assertNull(chapter.beginLoad())
    }

    @Test
    fun `loaded resources survive shared references and retire exactly once`() {
        val chapter = ReaderChapter(Chapter.create())
        chapter.ref()
        chapter.ref()
        val attempt = requireNotNull(chapter.beginLoad())
        val loader = FixtureLoader()
        assertTrue(chapter.attachLoader(attempt, loader))
        assertTrue(chapter.finishLoad(attempt, loader, emptyList(), null))
        chapter.unref()
        assertEquals(0, loader.recycleCount)
        assertSame(loader, chapter.pageLoader)
        chapter.unref()
        assertEquals(1, loader.recycleCount)
        assertNull(chapter.pageLoader)
        assertSame(ReaderChapter.State.Wait, chapter.state)
    }
}
