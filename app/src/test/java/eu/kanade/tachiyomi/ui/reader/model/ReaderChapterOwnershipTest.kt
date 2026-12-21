package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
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
        chapter.ref()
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
        chapter.unref()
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

    // KMK -->
    @Test
    fun `last reference cancels an unfinished preload but not a new owner's request`() {
        val chapter = ReaderChapter(Chapter.create())
        val abandoned = Job()
        chapter.ref()
        chapter.ref()
        val first = requireNotNull(chapter.beginLoad(abandoned))
        chapter.unref()
        assertTrue(abandoned.isActive)
        chapter.unref()
        assertTrue(abandoned.isCancelled)

        chapter.ref()
        val current = Job()
        val second = requireNotNull(chapter.beginLoad(current))
        chapter.failLoad(first, CancellationException("late callback"))
        assertTrue(current.isActive)
        val loader = FixtureLoader()
        assertTrue(chapter.attachLoader(second, loader))
        assertTrue(chapter.finishLoad(second, loader, emptyList(), null))
        chapter.unref()
        assertTrue(current.isActive)
        current.complete()
        assertEquals(1, loader.recycleCount)
    }

    @Test
    fun `late preload cannot create a loader for a retired chapter`() {
        val chapter = ReaderChapter(Chapter.create())
        chapter.ref()
        chapter.unref()
        assertNull(chapter.beginLoad())
        assertSame(ReaderChapter.State.Wait, chapter.state)
    }

    @Test
    fun `cancellation between load and publication releases an unowned chapter`() = runBlocking {
        val chapter = ReaderChapter(Chapter.create())
        val loader = FixtureLoader()
        val failure = runCatching {
            chapter.withLoadReference {
                val attempt = requireNotNull(chapter.beginLoad())
                assertTrue(chapter.attachLoader(attempt, loader))
                assertTrue(chapter.finishLoad(attempt, loader, emptyList(), null))
                throw CancellationException("Viewer closed")
            }
        }
        assertTrue(failure.exceptionOrNull() is CancellationException)
        assertEquals(1, loader.recycleCount)
        assertNull(chapter.pageLoader)
    }

    @Test
    fun `a published chapter outlives its temporary load reference`() = runBlocking {
        val chapter = ReaderChapter(Chapter.create())
        val loader = FixtureLoader()
        chapter.withLoadReference {
            val attempt = requireNotNull(chapter.beginLoad())
            assertTrue(chapter.attachLoader(attempt, loader))
            assertTrue(chapter.finishLoad(attempt, loader, emptyList(), null))
            chapter.ref()
        }
        assertEquals(0, loader.recycleCount)
        chapter.unref()
        assertEquals(1, loader.recycleCount)
    }

    @Test
    fun `a single chapter has distinct first and last boundaries`() {
        val only = ReaderChapter(Chapter.create())
        val start = ChapterTransition.Prev(only, null)
        val end = ChapterTransition.Next(only, null)
        assertEquals(2, setOf<ChapterTransition>(start, end).size)
        assertFalse(start.equals(end))
        assertFalse(start.endsBook)
        assertTrue(end.endsBook)
    }

    @Test
    fun `loading the next chapter is not book end and keeps the same boundary after navigation`() {
        val a = ReaderChapter(Chapter.create().copy(id = 1L, url = "a"))
        val b = ReaderChapter(Chapter.create().copy(id = 2L, url = "b"))
        val outgoing = ChapterTransition.Next(a, b)
        val incoming = ChapterTransition.Prev(b, a)
        assertFalse(outgoing.endsBook)
        assertTrue(outgoing.equals(incoming))
        assertEquals(outgoing.hashCode(), incoming.hashCode())
        assertEquals(1, setOf<ChapterTransition>(outgoing, incoming).size)
    }
    // KMK <--
}
