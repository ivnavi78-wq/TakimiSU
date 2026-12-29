package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

// KMK -->
class LinkRestorePolicyTest {
    private val shelf = BackupCategoryLink(2, 3, removed = false)
    private val dropped = shelf.copy(revision = 4, removed = true)
    private val track = BackupTracking(99, 20, mediaId = 7).getTrackImpl().copy(mangaId = 10, id = 30)
    private val bound = BackupTrackLink(99, 7, 3, removed = false)
    private val detached = bound.copy(revision = 4, removed = true)

    @Test
    fun `sync removes only the named shelf including the last one and replay does not rewrite`() {
        for (others in listOf(emptySet(), setOf(9L))) {
            val result = LinkRestorePolicy.categories(others + 2L, listOf(shelf), emptySet(), listOf(dropped), isSync = true)
            assertEquals(others, result.active)
            assertEquals(listOf(dropped), result.writes)
            val again = LinkRestorePolicy.categories(others, result.writes, emptySet(), listOf(dropped), isSync = true)
            assertEquals(LinkRestorePolicy.Categories(others, emptyList()), again)
        }
    }

    @Test
    fun `legacy replacement applies only without revisions and an empty section cannot clear`() {
        val old = setOf(2L)
        val next = setOf(9L)
        assertEquals(next, LinkRestorePolicy.categories(old, emptyList(), next, emptyList(), isSync = true).active)
        assertEquals(old, LinkRestorePolicy.categories(old, emptyList(), emptySet(), emptyList(), isSync = true).active)
        assertEquals(old + next, LinkRestorePolicy.categories(old, listOf(shelf), next, emptyList(), isSync = true).active)
    }

    @Test
    fun `manual import seeds removals without dropping active local links`() {
        val fresh = LinkRestorePolicy.categories(emptySet(), emptyList(), emptySet(), listOf(dropped), isSync = false)
        assertEquals(listOf(dropped), fresh.writes)
        val existing = LinkRestorePolicy.categories(setOf(2L), listOf(shelf), emptySet(), listOf(dropped), isSync = false)
        assertEquals(LinkRestorePolicy.Categories(setOf(2L), emptyList()), existing)
        assertEquals(
            LinkRestorePolicy.Binding(null, detached),
            LinkRestorePolicy.binding(null, null, null, detached, isSync = false),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, bound),
            LinkRestorePolicy.binding(track, bound, null, detached, isSync = false),
        )
    }

    @Test
    fun `old and legacy files cannot undo newer local removal even during manual import`() {
        for (sync in listOf(false, true)) {
            for (links in listOf(emptyList(), listOf(shelf))) {
                val result = LinkRestorePolicy.categories(emptySet(), listOf(dropped), setOf(2L), links, sync)
                assertEquals(LinkRestorePolicy.Categories(emptySet(), emptyList()), result)
            }
            for (link in listOf(null, bound)) {
                val result = LinkRestorePolicy.binding(null, detached, track, link, sync)
                assertEquals(LinkRestorePolicy.Binding(null, detached), result)
            }
        }
    }

    @Test
    fun `equal or newer active revisions restore the binding and shelf`() {
        for (revision in 4L..5L) {
            val link = bound.copy(revision = revision)
            val active = listOf(shelf.copy(revision = revision))
            val result = LinkRestorePolicy.categories(emptySet(), listOf(dropped), setOf(2L), active, isSync = true)
            assertEquals(LinkRestorePolicy.Categories(setOf(2L), active), result)
            assertEquals(
                LinkRestorePolicy.Binding(track, link),
                LinkRestorePolicy.binding(null, detached, track, link, isSync = true),
            )
        }
    }

    @Test
    fun `sync unlinks only the matching media and never rebinds two active titles`() {
        val other = detached.copy(mediaId = 8)
        assertEquals(
            LinkRestorePolicy.Binding(null, detached),
            LinkRestorePolicy.binding(track, bound, null, detached, isSync = true),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, bound),
            LinkRestorePolicy.binding(track, bound, null, other, isSync = true),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, null),
            LinkRestorePolicy.binding(null, other, track, null, isSync = true),
        )
        assertThrows(IllegalStateException::class.java) {
            LinkRestorePolicy.binding(track, bound, track.copy(remoteId = 8), other.copy(removed = false), isSync = true)
        }
    }

    @Test
    fun `progress and membership revisions can advance independently`() {
        val newer = bound.copy(revision = 10)
        val progress = track.copy(lastChapterRead = 12.0, libraryId = 31)
        assertEquals(
            LinkRestorePolicy.Binding(track.copy(lastChapterRead = 12.0), newer),
            LinkRestorePolicy.binding(track, newer, progress, bound, isSync = false),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, newer),
            LinkRestorePolicy.binding(track, bound, track, newer, isSync = true),
        )
        val active = listOf(shelf.copy(revision = 8))
        val result = LinkRestorePolicy.categories(setOf(2L), listOf(shelf), setOf(2L), active, isSync = true)
        assertEquals(LinkRestorePolicy.Categories(setOf(2L), active), result)
    }
}
// KMK <--
