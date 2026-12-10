package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.data.track.TrackStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga

// KMK -->
class LibraryUpdateGroupSelectionTest {
    private val library = listOf(
        item(id = 10, source = 11),
        item(id = 20, source = Long.MAX_VALUE),
        item(id = 30, source = 1),
        item(id = 40, source = Long.MAX_VALUE),
        item(id = 50, source = Long.MIN_VALUE),
    )

    @Test
    fun `source group uses the full ID and retains all titles in that source`() {
        assertEquals(listOf(20L, 40L), selectLibraryUpdateSourceGroup(library, Long.MAX_VALUE.toString()).map { it.id })
        assertEquals(listOf(50L), selectLibraryUpdateSourceGroup(library, Long.MIN_VALUE.toString()).map { it.id })
        // Source 1 is an identity, not position 1 in either the UI or sorted source list.
        assertEquals(listOf(30L), selectLibraryUpdateSourceGroup(library, "1").map { it.id })
    }

    @Test
    fun `absent or invalid source IDs never fall back to another source or the whole library`() {
        for (argument in listOf(null, "", " ", "source", "2", "9223372036854775808")) {
            assertTrue(selectLibraryUpdateSourceGroup(library, argument).isEmpty(), "Unexpected selection for $argument")
        }
    }

    @Test
    fun `a title in two tracker groups is updated from either group regardless of tracker order`() {
        for (statuses in listOf(
            listOf(TrackStatus.READING, TrackStatus.COMPLETED),
            listOf(TrackStatus.COMPLETED, TrackStatus.READING),
        )) {
            assertTrue(matchesLibraryUpdateTrackingGroup(TrackStatus.READING.int, statuses))
            assertTrue(matchesLibraryUpdateTrackingGroup(TrackStatus.COMPLETED.int, statuses))
            assertFalse(matchesLibraryUpdateTrackingGroup(TrackStatus.OTHER.int, statuses))
            assertFalse(matchesLibraryUpdateTrackingGroup(TrackStatus.DROPPED.int, statuses))
        }
    }

    @Test
    fun `unknown tracker status is untracked only when no recognized tracker remains`() {
        for (statuses in listOf(emptyList(), listOf(null), listOf(null, null))) {
            assertTrue(matchesLibraryUpdateTrackingGroup(TrackStatus.OTHER.int, statuses))
            assertFalse(matchesLibraryUpdateTrackingGroup(TrackStatus.READING.int, statuses))
        }
        val statuses = listOf(null, TrackStatus.READING, null)
        assertTrue(matchesLibraryUpdateTrackingGroup(TrackStatus.READING.int, statuses))
        assertFalse(matchesLibraryUpdateTrackingGroup(TrackStatus.OTHER.int, statuses))
        assertFalse(matchesLibraryUpdateTrackingGroup(-1, statuses))
    }

    private fun item(id: Long, source: Long) = LibraryManga(
        manga = Manga.create().copy(id = id, source = source),
        categories = listOf(0),
        totalChapters = 0,
        readCount = 0,
        bookmarkCount = 0,
        bookmarkReadCount = 0,
        chapterFlags = 0,
        latestUpload = 0,
        chapterFetchedAt = 0,
        lastRead = 0,
    )
}
// KMK <--
