package eu.kanade.tachiyomi.data.sync

import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

// KMK -->
class SyncEntrySelectionTest {
    @Test
    fun selectedSectionsForOutsideLibraryReading() {
        for (mask in 0 until 64) {
            val settings = SyncSettings(
                readEntries = mask and 1 != 0,
                categories = mask and 2 != 0,
                chapters = mask and 4 != 0,
                history = mask and 8 != 0,
                tracking = mask and 16 != 0,
                customInfo = mask and 32 != 0,
            )
            val row = BackupManga(
                12, "/outside", favorite = false,
                categories = listOf(1), chapters = listOf(BackupChapter("/c", "one")),
                history = listOf(BackupHistory("/c", 1000)), tracking = listOf(BackupTracking(1, 1, mediaId = 2)),
                categoryLinks = listOf(BackupCategoryLink(1, 3, false), BackupCategoryLink(2, 2, true)),
                trackLinks = listOf(BackupTrackLink(1, 2, 2, false), BackupTrackLink(4, 8, 3, true)),
                customTitle = "edited", customDescription = "custom", customStatus = 3, customModifiedAt = 42L,
            )
            check(acceptsSyncEntry(null, row, settings.readEntries) == settings.readEntries)
            val local = Manga.create().copy(id = 1, source = 12, url = "/outside")
            check(acceptsSyncEntry(local, row, settings.readEntries) == settings.readEntries)
            check(!acceptsSyncEntry(local.copy(favoriteModifiedAt = 100), row, settings.readEntries))
            row.favoriteModifiedAt = 100
            check(!acceptsSyncEntry(null, row, settings.readEntries))
            row.favorite = true
            check(acceptsSyncEntry(local, row, settings.readEntries))
            row.dropPartsNotSynced(settings)
            check(row.categories.isNotEmpty() == settings.categories)
            check(row.categoryLinks.isNotEmpty() == settings.categories)
            check(row.trackLinks.isNotEmpty() == settings.tracking)
            check(row.chapters.isNotEmpty() == settings.chapters)
            check(row.history.isNotEmpty() == settings.history)
            check(row.tracking.isNotEmpty() == settings.tracking)
            check((row.customTitle != null) == settings.customInfo)
            check((row.customDescription != null) == settings.customInfo)
            check((row.customStatus != 0) == settings.customInfo)
            check((row.customModifiedAt != 0L) == settings.customInfo)
            val tombstone = BackupManga(12, "/clear", customModifiedAt = 43L, customCleared = true)
            tombstone.dropPartsNotSynced(settings)
            check(tombstone.customCleared == settings.customInfo)
            check((tombstone.customModifiedAt != 0L) == settings.customInfo)
        }
    }
}
// KMK <--
