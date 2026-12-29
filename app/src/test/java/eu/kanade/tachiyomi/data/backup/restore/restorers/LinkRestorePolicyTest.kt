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
    private val replacement = track.copy(remoteId = 8, libraryId = 35, lastChapterRead = 1.0)
    private val rebound = bound.copy(mediaId = 8, revision = 2)
    private val otherRemoval = rebound.copy(revision = 5, removed = true)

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
    fun `keyed manual assignments are additive even without link revisions`() {
        val previous = setOf(1L)
        val restored = setOf(9L)
        val result = LinkRestorePolicy.categories(
            previous,
            emptyList(),
            restored,
            emptyList(),
            isSync = false,
            hasIdentities = true,
        )
        assertEquals(previous + restored, result.active)
        assertEquals(restored, LinkRestorePolicy.categories(previous, emptyList(), restored, emptyList(), isSync = false).active)
    }

    @Test
    fun `manual import seeds removals without dropping active local links`() {
        val fresh = LinkRestorePolicy.categories(emptySet(), emptyList(), emptySet(), listOf(dropped), isSync = false)
        assertEquals(listOf(dropped), fresh.writes)
        val existing = LinkRestorePolicy.categories(setOf(2L), listOf(shelf), emptySet(), listOf(dropped), isSync = false)
        assertEquals(LinkRestorePolicy.Categories(setOf(2L), emptyList()), existing)
        assertEquals(
            LinkRestorePolicy.Binding(null, listOf(detached)),
            LinkRestorePolicy.binding(null, emptyList(), null, listOf(detached), isSync = false),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, listOf(otherRemoval)),
            LinkRestorePolicy.binding(track, listOf(bound), null, listOf(detached, otherRemoval), isSync = false),
        )
    }

    @Test
    fun `old and legacy files cannot undo newer local removal even during manual import`() {
        for (sync in listOf(false, true)) {
            for (links in listOf(emptyList(), listOf(shelf))) {
                val result = LinkRestorePolicy.categories(emptySet(), listOf(dropped), setOf(2L), links, sync)
                assertEquals(LinkRestorePolicy.Categories(emptySet(), emptyList()), result)
            }
            for (links in listOf(emptyList(), listOf(bound))) {
                val result = LinkRestorePolicy.binding(null, listOf(detached), track, links, sync)
                assertEquals(LinkRestorePolicy.Binding(null, emptyList()), result)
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
                LinkRestorePolicy.Binding(track, listOf(link)),
                LinkRestorePolicy.binding(null, listOf(detached), track, listOf(link), isSync = true),
            )
        }
    }

    @Test
    fun `a removal affects only its media and survives alongside another live binding`() {
        assertEquals(
            LinkRestorePolicy.Binding(null, listOf(detached)),
            LinkRestorePolicy.binding(track, listOf(bound), null, listOf(detached), isSync = true),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, listOf(otherRemoval)),
            LinkRestorePolicy.binding(track, listOf(bound), null, listOf(otherRemoval), isSync = true),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, emptyList()),
            LinkRestorePolicy.binding(null, listOf(otherRemoval), track, emptyList(), isSync = true),
        )
    }

    @Test
    fun `explicit rebind writes removal first without copying progress and remains stable on a third device`() {
        val old = track.copy(lastChapterRead = 70.0)
        val archive = listOf(rebound, detached)
        val result = LinkRestorePolicy.binding(old, listOf(bound), replacement, archive, isSync = true)
        assertEquals(LinkRestorePolicy.Binding(replacement, listOf(detached, rebound)), result)
        val replay = LinkRestorePolicy.binding(replacement, result.writes, replacement, archive, isSync = true)
        assertEquals(LinkRestorePolicy.Binding(replacement, emptyList()), replay)
        // The third device still tracks the first work and has not observed the switch.
        for (links in listOf(emptyList(), listOf(bound))) {
            val late = LinkRestorePolicy.binding(replacement, result.writes, old, links, isSync = true)
            assertEquals(LinkRestorePolicy.Binding(replacement, emptyList()), late)
        }
    }

    @Test
    fun `local removal wins over a stale new binding even when the original was also removed`() {
        val local = listOf(bound, otherRemoval)
        val archive = listOf(rebound, detached)
        val result = LinkRestorePolicy.binding(track, local, replacement, archive, isSync = true)
        assertEquals(LinkRestorePolicy.Binding(null, listOf(detached)), result)
        val manual = LinkRestorePolicy.binding(track, local, replacement, archive, isSync = false)
        assertEquals(LinkRestorePolicy.Binding(track, emptyList()), manual)
    }

    @Test
    fun `active conflict survives missing older or tied removal and manual imports never rebind`() {
        for (edit in listOf(null, detached.copy(revision = 2), detached.copy(revision = 3))) {
            assertThrows(IllegalStateException::class.java) {
                LinkRestorePolicy.binding(track, listOf(bound), replacement, listOfNotNull(rebound, edit), isSync = true)
            }
        }
        assertThrows(IllegalStateException::class.java) {
            LinkRestorePolicy.binding(track, listOf(bound), replacement, listOf(rebound, detached), isSync = false)
        }
    }

    @Test
    fun `multiple historical removals are restored before a live binding and stay independent`() {
        val third = detached.copy(mediaId = 9, revision = 2)
        val incoming = listOf(rebound, detached, third)
        val result = LinkRestorePolicy.binding(null, emptyList(), replacement, incoming, isSync = false)
        assertEquals(replacement, result.track)
        assertEquals(rebound, result.writes.last())
        assertEquals(setOf(detached, third), result.writes.dropLast(1).toSet())
        val next = detached.copy(revision = 7)
        val update = LinkRestorePolicy.binding(replacement, result.writes, null, listOf(next, third), isSync = true)
        assertEquals(LinkRestorePolicy.Binding(replacement, listOf(next)), update)
    }

    @Test
    fun `progress and membership revisions can advance independently`() {
        val newer = bound.copy(revision = 10)
        val progress = track.copy(lastChapterRead = 12.0, libraryId = 31)
        assertEquals(
            LinkRestorePolicy.Binding(track.copy(lastChapterRead = 12.0), emptyList()),
            LinkRestorePolicy.binding(track, listOf(newer), progress, listOf(bound), isSync = false),
        )
        assertEquals(
            LinkRestorePolicy.Binding(track, listOf(newer)),
            LinkRestorePolicy.binding(track, listOf(bound), track, listOf(newer), isSync = true),
        )
        val active = listOf(shelf.copy(revision = 8))
        val result = LinkRestorePolicy.categories(setOf(2L), listOf(shelf), setOf(2L), active, isSync = true)
        assertEquals(LinkRestorePolicy.Categories(setOf(2L), active), result)
    }
}
// KMK <--
