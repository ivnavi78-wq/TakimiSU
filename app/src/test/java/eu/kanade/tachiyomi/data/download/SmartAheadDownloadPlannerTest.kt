package eu.kanade.tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SmartAheadDownloadPlannerTest {
    private fun chapter(id: Long, number: Double, read: Boolean = false, downloaded: Boolean = false, name: String = "Chapter ${number.toInt()}") =
        SmartAheadChapterItem(id, number, read, downloaded, name)

    @Test
    fun `downloaded alternate translation occupies its logical slot`() {
        val chapters = listOf(
            chapter(1, 1.0, read = true),
            chapter(2, 2.0),
            chapter(3, 2.0, downloaded = true),
            chapter(4, 3.0),
            chapter(5, 4.0),
        )
        assertEquals(listOf(4L), SmartAheadDownloadPlanner.buildPlanForManga(chapters, 2).chapterIdsToDownload)
    }

    @Test
    fun `different seasons and split parts do not collapse`() {
        val chapters = listOf(
            chapter(1, 1.0, name = "Season 1 Chapter 1"),
            chapter(2, 1.0, name = "Season 2 Chapter 1"),
            chapter(3, 2.0, name = "Chapter 2 part 1 of 2"),
            chapter(4, 2.0, name = "Chapter 2 part 2 of 2"),
        )
        assertEquals(listOf(1L, 2L, 3L, 4L), SmartAheadDownloadPlanner.buildPlanForManga(chapters, 4).chapterIdsToDownload)
    }

    @Test
    fun `automatic cleanup stays disabled even for downloaded read chapters`() {
        val plan = SmartAheadDownloadPlanner.buildPlanForManga(
            listOf(chapter(1, 1.0, read = true, downloaded = true), chapter(2, 2.0)),
            cleanupRead = true,
        )
        assertTrue(plan.chapterIdsToDelete.isEmpty())
        assertEquals(listOf(2L), plan.chapterIdsToDownload)
    }

    // KMK -->
    @Test
    fun `unread alternate after last read does not consume a slot or hide another season`() {
        val queue = listOf(
            chapter(1, 1.0, read = true, name = "Season 1 Chapter 1"),
            chapter(2, 1.0, name = "Season 1 Chapter 1"),
            chapter(3, 1.0, name = "Season 2 Chapter 1"),
            chapter(4, 2.0, name = "Season 2 Chapter 2"),
        )
        assertEquals(listOf(3L, 4L), SmartAheadDownloadPlanner.buildPlanForManga(queue, 2).chapterIdsToDownload)
    }
    // KMK <--

    @Test
    fun `battery and wifi constraints fail closed`() {
        assertFalse(SmartAheadDownloadPlanner.canRunNow(false, 100))
        assertFalse(SmartAheadDownloadPlanner.canRunNow(true, -1))
        assertFalse(SmartAheadDownloadPlanner.canRunNow(true, 29))
        assertTrue(SmartAheadDownloadPlanner.canRunNow(true, 30))
    }
}
