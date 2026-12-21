package eu.kanade.tachiyomi.ui.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TakimiLibraryAuditTest {
    private val now = 1_740_000_000_000L
    private val day = 86_400_000L
    private val shelf = 17L
    private fun manga(id: Long, age: Long) = AuditMangaSnapshot(
        mangaId = id,
        sourceId = 2L,
        title = "Fixture",
        isOngoing = true,
        isPinned = false,
        categoryIds = listOf(3L),
        latestChapterNumber = 10.0,
        latestChapterTimestamp = now - age * day,
        unreadCount = 0,
        mangaUrl = "/fixture/$id",
    )

    @Test
    fun `freeze includes threshold but excludes newer pinned completed and future releases`() {
        val candidates = listOf(
            manga(101, 90),
            manga(102, 89),
            manga(103, 120).copy(isPinned = true),
            manga(104, 120).copy(isOngoing = false),
            manga(105, -1),
            manga(106, 120).copy(mangaUrl = null),
            manga(107, 120).copy(categoryIds = listOf(shelf)),
        )
        val plan = TakimiLibraryAudit.planAutoFreeze(candidates, shelf, staleDays = 90, nowMillis = now)
        assertEquals(listOf(101L), plan.map { it.mangaId })
        assertEquals(listOf(shelf), plan.single().targetCategoryIds)
        assertEquals(90L, plan.single().daysSinceUpdate)
    }

    @Test
    fun `legacy identity repair preserves original shelves and chapter state`() {
        val original = FrozenMangaRecord(101, listOf(3, 9), shelf, 12.0, now, now)
        assertEquals(original.copy(sourceId = 2L, mangaUrl = "/fixture"), original.recoverIdentity(2, "/fixture", true, setOf(shelf)))
        assertNull(original.recoverIdentity(2, "/fixture", true, setOf(shelf, 3)))
        assertNull(original.recoverIdentity(2, "/fixture", false, setOf(shelf)))
        assertNull(original.copy(sourceId = 3).recoverIdentity(2, "/fixture", true, setOf(shelf)))
        assertNull(original.copy(mangaUrl = "/other").recoverIdentity(2, "/fixture", true, setOf(shelf)))
    }

    // KMK -->
    @Test
    fun `backup review counts only omitted marks and needs approval for every moved title`() {
        val marks = (1L..14L).map { id ->
            val record = FrozenMangaRecord(id, listOf(3), shelf, 12.0, now, now)
            FrozenReviewEntry(record, "Fixture $id", 2, "/$id", true, if (id == 14L) setOf(shelf) else setOf(3))
        }
        val review = FrozenReview(marks.size, marks)
        val moved = (1L..13L).toSet()
        assertEquals(13, review.omitted)
        assertEquals(0, review.unavailable)
        assertTrue(!review.missingOwner)
        assertTrue(!review.coversOmissions(emptySet()))
        assertTrue(!review.coversOmissions(moved - 13L + 14L))
        assertTrue(review.coversOmissions(moved))
        val current = marks.associate { it.record.mangaId to it.record }
        val approved = review.entries.filter { it.record.mangaId in moved }
        val remaining = checkNotNull(reviewedFrozenState(current, approved))
        assertEquals(mapOf(14L to marks.last().record), remaining)
        assertEquals(14, current.size)
        assertEquals(0, FrozenReview(1, listOf(marks.last())).omitted)
    }

    @Test
    fun `missing owners and conflicting identities never authorize complete export`() {
        val record = FrozenMangaRecord(101, listOf(3), shelf, 12.0, now, now, sourceId = 5)
        val moved = FrozenReviewEntry(record, "Fixture", 5, "/fixture", true, setOf(3))
        val missing = FrozenReview(2, listOf(moved))
        assertTrue(missing.missingOwner)
        assertEquals(1, missing.unavailable)
        assertTrue(!missing.coversOmissions(setOf(101L)))
        val conflict = FrozenReview(1, listOf(moved.copy(source = 6)))
        assertTrue(!conflict.missingOwner)
        assertEquals(1, conflict.omitted)
        assertTrue(conflict.entries.isEmpty())
        assertTrue(!conflict.coversOmissions(setOf(101L)))
    }

    @Test
    fun `review only removes selected obsolete marks and preserves the other records`() {
        val original = FrozenMangaRecord(101, listOf(3, 9), shelf, 12.0, now, now)
        val current = (101L..115L).associateWith { original.copy(mangaId = it) }
        val link = FrozenReviewEntry(original, "Fixture", 2, "/fixture", true, setOf(shelf))
        val moved = link.copy(record = current.getValue(102), shelves = setOf(3, 9))
        val removed = link.copy(record = current.getValue(103), favorite = false)
        assertEquals("linkable", link.reviewReason)
        assertEquals("moved", moved.reviewReason)
        assertEquals("not_favorite", removed.reviewReason)
        assertEquals("extra_shelves", link.copy(shelves = setOf(shelf, 9)).reviewReason)
        assertEquals("identity_mismatch", moved.copy(record = original.copy(sourceId = 3)).reviewReason)
        val next = checkNotNull(reviewedFrozenState(current, listOf(link, moved, removed)))
        assertEquals(original.copy(sourceId = 2L, mangaUrl = "/fixture"), next[101])
        assertEquals(current.filterKeys { it >= 104 }, next - 101L)
        assertEquals(15, current.size)
        assertNull(moved.repair)
        assertNull(removed.repair)
    }

    @Test
    fun `stale duplicate and conflicting reviews reject the entire batch`() {
        val original = FrozenMangaRecord(101, listOf(3, 9), shelf, 12.0, now, now)
        val moved = FrozenReviewEntry(original, "Fixture", 2, "/fixture", true, setOf(9))
        val another = original.copy(mangaId = 102, sourceId = 3)
        val current = mapOf(101L to original, 102L to another)
        assertNull(reviewedFrozenState(current, listOf(moved, moved.copy(record = another))))
        assertNull(reviewedFrozenState(current, listOf(moved, moved)))
        assertNull(reviewedFrozenState(current, listOf(moved.copy(record = original.copy(frozenAtMillis = now + 1)))))
        assertNull(reviewedFrozenState(current, listOf(moved.copy(url = ""))))
        assertNull(reviewedFrozenState(current, emptyList()))
    }

    @Test
    fun `one conflicting freeze does not block the other fourteen or overwrite local state`() {
        val incoming = (1L..15L).map { FrozenMangaRecord(it, listOf(3, 9), shelf, 12.0, now, now, 2, "/$it") }
        val newer = incoming.first().copy(lastKnownChapterNumber = 15.0)
        val legacy = incoming[1].copy(originalCategoryIds = listOf(9, 3), sourceId = null, mangaUrl = null)
        val current = mapOf(1L to newer, 2L to legacy)
        var stored = current
        var writes = 0
        val result = mergeFrozenRecords(current, emptySet(), incoming) {
            stored = it
            writes++
            true
        }
        assertEquals(FrozenImportResult(14, 1), result)
        assertEquals(1, writes)
        assertEquals(newer, stored[1])
        assertEquals(incoming.drop(1), incoming.drop(1).map { stored[it.mangaId] })
        assertEquals(result, mergeFrozenRecords(stored, emptySet(), incoming) { error("repeat restore wrote again") })
    }

    @Test
    fun `duplicates exemptions and failed writes never count as restored`() {
        val item = FrozenMangaRecord(1, emptyList(), shelf, 12.0, now, now, 2, "/1")
        val legacy = item.copy(originalCategoryIds = listOf(0L), sourceId = null)
        val duplicate = item.copy(mangaId = 2, mangaUrl = "/2")
        val exempt = item.copy(mangaId = 3, mangaUrl = "/3")
        val present = item.copy(mangaId = 4, mangaUrl = "/4")
        val current = mapOf(1L to legacy, 4L to present)
        val result = mergeFrozenRecords(current, setOf(3L), listOf(item, duplicate, duplicate, exempt, present)) { pending ->
            assertEquals(mapOf(1L to item, 4L to present), pending)
            false
        }
        assertEquals(FrozenImportResult(1, 3, 1), result)
        assertEquals(legacy, current[1])
    }
    // KMK <--

    @Test
    fun `invalid target shelf never produces a freeze action`() {
        assertTrue(TakimiLibraryAudit.planAutoFreeze(listOf(manga(108, 200)), 0L, nowMillis = now).isEmpty())
    }
}
