package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class TrackerRestorePolicyTest {
    private fun fixture(media: Long = 42, progress: Float = 3F, library: Long = 10) =
        BackupTracking(syncId = 1, libraryId = library, mediaId = media, lastChapterRead = progress)

    @Test
    fun `existing local binding and library ID survive matching remote progress`() {
        val local = fixture().getTrackImpl().copy(id = 7, mangaId = 9)
        val incoming = fixture(progress = 8F, library = 99).getTrackImpl()
        val merged = TrackerRestorePolicy.mergeExisting(local, incoming)
        assertEquals(local.copy(lastChapterRead = 8.0), merged)
        assertEquals(local, TrackerRestorePolicy.mergeExisting(local, fixture(progress = 1F).getTrackImpl()))
    }

    @Test
    fun `different media on same tracker is never silently rebound`() {
        val local = fixture()
        val other = fixture(media = 43)
        assertThrows(IllegalStateException::class.java) {
            TrackerRestorePolicy.mergeExisting(local.getTrackImpl(), other.getTrackImpl())
        }
        assertThrows(IllegalStateException::class.java) {
            TrackerRestorePolicy.mergeSnapshots(listOf(local), listOf(other))
        }
    }

    @Test
    fun `unknown media requires matching nonempty URL`() {
        val unknown = fixture(media = 0)
        assertThrows(IllegalStateException::class.java) {
            TrackerRestorePolicy.mergeSnapshots(listOf(unknown), listOf(unknown))
        }
        val identified = unknown.copy(trackingUrl = "fixture")
        assertEquals(identified, TrackerRestorePolicy.mergeSnapshots(listOf(identified), listOf(identified)).single())
    }

    @Test
    fun `matching snapshots preserve progress and preferred fields without mutating inputs`() {
        val preferred = fixture(progress = 3F, library = 10)
        val other = fixture(progress = 8F, library = 20)
        val extra = fixture().copy(syncId = 2)
        val merged = TrackerRestorePolicy.mergeSnapshots(listOf(preferred), listOf(other, extra))
        assertEquals(preferred.copy(lastChapterRead = 8F), merged.single { it.syncId == 1 })
        assertEquals(extra, merged.single { it.syncId == 2 })
        assertEquals(3F, preferred.lastChapterRead)
    }

    @Test
    fun `duplicate trackers and invalid progress fail validation`() {
        assertThrows(IllegalStateException::class.java) {
            TrackerRestorePolicy.validate(listOf(fixture(), fixture()))
        }
        for (invalid in listOf(-1F, Float.NaN, Float.POSITIVE_INFINITY)) {
            assertThrows(IllegalStateException::class.java) {
                TrackerRestorePolicy.validate(listOf(fixture(progress = invalid)))
            }
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun `legacy media ID participates in binding checks`() {
        val legacy = fixture(media = 0).copy(mediaIdInt = 42)
        assertEquals(legacy, TrackerRestorePolicy.mergeSnapshots(listOf(legacy), listOf(fixture())).single())
    }
}
