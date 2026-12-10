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

    @Test
    fun `invalid target shelf never produces a freeze action`() {
        assertTrue(TakimiLibraryAudit.planAutoFreeze(listOf(manga(108, 200)), 0L, nowMillis = now).isEmpty())
    }
}
