package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

class SyncApplyPolicyTest {
    private fun fixture() = Manga.create().copy(id = 7, source = 1, url = "/fixture")

    @Test
    fun `scheduler bookkeeping is not an apply conflict`() {
        val local = fixture()
        SyncApplyPolicy.requireUnchanged(
            local,
            local.copy(lastUpdate = 10, nextUpdate = 20, fetchInterval = 3, coverLastModified = 4, lastModifiedAt = 5),
        )
    }

    @Test
    fun `local edits and version changes invalidate earlier restore decisions`() {
        val local = fixture()
        for (changed in listOf(
            local.copy(notes = "changed"),
            local.copy(version = local.version + 1),
            local.copy(ogTitle = "changed"),
            local.copy(viewerFlags = 1),
            local.copy(favoriteModifiedAt = 50),
            local.copy(id = 8),
        )) {
            assertThrows(IllegalStateException::class.java) {
                SyncApplyPolicy.requireUnchanged(local, changed)
            }
        }
    }

    @Test
    fun `creation or deletion after planning cannot silently replace an entry`() {
        SyncApplyPolicy.requireUnchanged(null, null)
        val local = fixture()
        assertThrows(IllegalStateException::class.java) {
            SyncApplyPolicy.requireUnchanged(null, local)
        }
        assertThrows(IllegalStateException::class.java) {
            SyncApplyPolicy.requireUnchanged(local, null)
        }
    }

    @Test
    fun `category membership comparison ignores order but detects removed or duplicated links`() {
        SyncApplyPolicy.requireUnchangedCategories(listOf(1, 2), listOf(2, 1))
        assertThrows(IllegalStateException::class.java) {
            SyncApplyPolicy.requireUnchangedCategories(listOf(1, 2), listOf(1))
        }
        assertThrows(IllegalStateException::class.java) {
            SyncApplyPolicy.requireUnchangedCategories(listOf(1, 2), listOf(1, 2, 2))
        }
    }
}
