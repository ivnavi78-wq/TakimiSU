package mihon.domain.migration.usecases

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TakimiMigrationJournalTest {
    private fun entry(from: Long, to: Long) = TakimiMigrationJournal.Entry(
        original = TakimiMigrationJournal.Identity(from, 1L, "/original"),
        destination = TakimiMigrationJournal.Identity(to, 2L, "/destination"),
        replace = true,
        flags = 0,
        originalDateAdded = 1L,
        originalFavorite = true,
    )

    @Test
    fun `independent entries and empty journal are valid`() {
        assertTrue(TakimiMigrationJournal.validEntries(emptyList()))
        assertTrue(TakimiMigrationJournal.validEntries(listOf(entry(1, 2), entry(3, 4))))
    }

    @Test
    fun `overlapping entries are rejected in every direction`() {
        val first = entry(1, 2)
        for (other in listOf(entry(1, 3), entry(3, 1), entry(2, 3), entry(3, 2), entry(2, 1), first)) {
            assertFalse(TakimiMigrationJournal.validEntries(listOf(first, other)))
        }
    }

    @Test
    fun `invalid identities prevent recovery of entire journal`() {
        val valid = entry(1, 2)
        for (invalid in listOf(
            entry(3, 3),
            entry(0, 3),
            entry(3, -1),
            entry(3, 4).copy(original = TakimiMigrationJournal.Identity(3, 1, " ")),
            entry(3, 4).copy(destination = TakimiMigrationJournal.Identity(4, 2, "")),
        )) {
            assertFalse(TakimiMigrationJournal.validEntries(listOf(valid, invalid)))
        }
    }

    @Test
    fun `journal accepts legitimate recovery stages`() {
        for (stage in TakimiMigrationJournal.Stage.entries) {
            assertTrue(TakimiMigrationJournal.validEntries(listOf(entry(1, 2).copy(stage = stage))))
        }
    }

    @Test
    fun `journal bridge must belong to original and have valid donor identity`() {
        val entry = entry(1, 2)
        val bridge = eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink(
            primaryMangaId = 1, bridgeMangaId = 3, bridgeSourceId = 7,
            bridgeSourceName = "fixture", bridgeUrl = "/donor", maxBridgedChapter = 10.0,
        )
        assertTrue(TakimiMigrationJournal.validEntries(listOf(entry.copy(originalBridge = bridge))))
        for (invalid in listOf(bridge.copy(primaryMangaId = 2), bridge.copy(bridgeMangaId = 1),
            bridge.copy(bridgeMangaId = 0), bridge.copy(bridgeUrl = " "))) {
            assertFalse(TakimiMigrationJournal.validEntries(listOf(entry.copy(originalBridge = invalid))))
        }
    }
}
