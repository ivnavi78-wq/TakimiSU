package eu.kanade.tachiyomi.data.download

import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.model.Page
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

// KMK -->
class DownloadProgressTest {
    @Test
    fun `resume index uses original pages and the first split segment only`() {
        assertEquals("001", Downloader.existingPageKey("001.png"))
        assertEquals("1000", Downloader.existingPageKey("1000__001.jpg"))
        for (name in listOf("001.tmp", "1000__002.jpg", "ComicInfo.xml", ".nomedia", "001")) {
            assertEquals(null, Downloader.existingPageKey(name))
        }
    }

    @Test
    fun `final inventory requires each page and contiguous split segments`() {
        val split = listOf("001__002.jpg", "002.png", "001__001.jpg", "ComicInfo.xml")
        assertEquals(true, Downloader.hasCompletePages(split, 2))
        for (names in listOf(
            split - "001__001.jpg",
            split + "001.png",
            split + "002.gif",
            split + "002.tmp",
            listOf("001.jpg", "003.jpg"),
            listOf("001__001.jpg", "001__003.jpg", "002.jpg"),
        )) {
            assertEquals(false, Downloader.hasCompletePages(names, 2))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `progress follows the current page list through replacement and reset`() = runTest {
        val download = Download(mockk(), Manga.create(), Chapter.create())
        val observed = mutableListOf<Int>()
        backgroundScope.launch { download.progressFlow.toList(observed) }
        advanceTimeBy(100)

        val first = Page(0).apply { progress = 80 }
        download.pages = listOf(first, Page(1))
        advanceTimeBy(100)
        val replacement = Page(0).apply { progress = 10 }
        download.pages = listOf(replacement)
        advanceTimeBy(100)
        first.progress = 100
        advanceTimeBy(100)
        replacement.progress = 70
        advanceTimeBy(100)
        download.pages = emptyList()
        advanceTimeBy(100)
        assertEquals(0, download.progress)
        download.pages = null
        advanceTimeBy(100)
        assertEquals(listOf(0, 40, 10, 70, 0), observed)
    }
}
// KMK <--
