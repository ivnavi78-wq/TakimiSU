package mihon.domain.migration.usecases

import kotlinx.serialization.decodeFromString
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
            primaryMangaId = 1,
            bridgeMangaId = 3,
            bridgeSourceId = 7,
            bridgeSourceName = "fixture",
            bridgeUrl = "/donor",
            maxBridgedChapter = 10.0,
        )
        assertTrue(TakimiMigrationJournal.validEntries(listOf(entry.copy(originalBridge = bridge))))
        for (invalid in listOf(
            bridge.copy(primaryMangaId = 2),
            bridge.copy(bridgeMangaId = 1),
            bridge.copy(bridgeMangaId = 0),
            bridge.copy(bridgeUrl = " "),
        )) {
            assertFalse(TakimiMigrationJournal.validEntries(listOf(entry.copy(originalBridge = invalid))))
        }
    }

    @Test
    fun `new operation requires complete snapshots and unique operation identifier`() {
        val first = entry(1, 2).copy(
            operationId = "operation-a",
            destinationFavoriteBefore = false,
            destinationDateAddedBefore = 0,
            destinationDateAddedAfter = 1,
        )
        assertTrue(TakimiMigrationJournal.validEntries(listOf(first)))
        // KMK -->
        assertTrue(TakimiMigrationJournal.validEntries(listOf(first.copy(originalRevision = 0L))))
        for (invalid in listOf(-1L, Long.MAX_VALUE)) {
            assertFalse(TakimiMigrationJournal.validEntries(listOf(first.copy(originalRevision = invalid))))
        }
        assertFalse(TakimiMigrationJournal.validEntries(listOf(entry(1, 2).copy(originalRevision = 1L))))
        // KMK <--
        assertFalse(TakimiMigrationJournal.validEntries(listOf(first.copy(destinationDateAddedAfter = null))))
        assertFalse(TakimiMigrationJournal.validEntries(listOf(first.copy(destinationDateAddedBefore = -1))))
        assertFalse(
            TakimiMigrationJournal.validEntries(
                listOf(
                    first,
                    entry(3, 4).copy(
                        operationId = first.operationId,
                        destinationFavoriteBefore = true,
                        destinationDateAddedBefore = 1,
                        destinationDateAddedAfter = 1,
                    ),
                ),
            ),
        )
    }

    @Test
    fun `legacy journal decodes without new snapshot fields`() {
        val raw = """[{"original":{"id":1,"source":1,"url":"/original"},"destination":{"id":2,"source":2,"url":"/destination"},"replace":true,"flags":0,"originalDateAdded":1,"originalFavorite":true}]"""
        val entries = kotlinx.serialization.json.Json.decodeFromString<List<TakimiMigrationJournal.Entry>>(raw)
        assertTrue(TakimiMigrationJournal.validEntries(entries))
        assertTrue(entries.single().operationId.isEmpty())
        assertTrue(entries.single().destinationDateAddedAfter == null)
    }

    @Test
    fun `checkpoint cannot skip stages or advance after an uncommitted transition`() {
        val preparing = entry(1, 2).copy(operationId = "first")
        val stored = listOf(preparing)
        val stage = TakimiMigrationJournal.Stage.DESTINATION_SAVED
        val candidate = checkNotNull(TakimiMigrationJournal.nextCheckpoint(stored, preparing, stage))
        check(stored.single().stage == TakimiMigrationJournal.Stage.PREPARING)
        check(TakimiMigrationJournal.nextCheckpoint(stored, candidate.single(), TakimiMigrationJournal.Stage.METADATA_SAVED) == null)
        check(TakimiMigrationJournal.nextCheckpoint(stored, preparing, TakimiMigrationJournal.Stage.BRIDGE_SAVED) == null)
        check(TakimiMigrationJournal.nextCheckpoint(candidate, preparing, stage) == null)
        check(TakimiMigrationJournal.nextCheckpoint(candidate, candidate.single(), TakimiMigrationJournal.Stage.METADATA_SAVED) != null)
    }

    @Test
    fun `stale operation cannot remove a newer checkpoint with same manga identities`() {
        val old = entry(1, 2).copy(operationId = "old")
        val current = old.copy(operationId = "new")
        val stored = listOf(current)
        check(TakimiMigrationJournal.withoutCheckpoint(stored, old) == null)
        check(TakimiMigrationJournal.nextCheckpoint(stored, old, TakimiMigrationJournal.Stage.DESTINATION_SAVED) == null)
        check(TakimiMigrationJournal.withoutCheckpoint(stored, current) == emptyList<TakimiMigrationJournal.Entry>())
    }

    @Test
    fun `pending donor is reserved even when not original or destination`() {
        val bridge = eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink(
            primaryMangaId = 1,
            bridgeMangaId = 3,
            bridgeSourceId = 7,
            bridgeSourceName = "fixture",
            bridgeUrl = "/donor",
            maxBridgedChapter = 10.0,
        )
        val pending = listOf(entry(1, 2).copy(originalBridge = bridge))
        assertFalse(TakimiMigrationJournal.permitsChange(true, pending, longArrayOf(3, 4)))
        assertFalse(TakimiMigrationJournal.permitsChange(false, emptyList(), longArrayOf(4, 5)))
        assertTrue(TakimiMigrationJournal.permitsChange(true, pending, longArrayOf(4, 5)))
        assertFalse(TakimiMigrationJournal.validEntries(pending + entry(3, 4)))
        // Donor promotion is one operation, not an overlap between entries.
        assertTrue(TakimiMigrationJournal.validEntries(listOf(entry(1, 3).copy(originalBridge = bridge))))
    }

    // KMK -->
    @Test
    fun `destination revision is recorded once and cannot be substituted by a later checkpoint`() {
        val journal = TakimiMigrationJournal
        val initial = entry(1, 2).copy(
            operationId = "staged",
            originalRevision = 7L,
            destinationFavoriteBefore = false,
            destinationDateAddedBefore = 0L,
            destinationDateAddedAfter = 100L,
        )
        val destination = TakimiMigrationJournal.Stage.DESTINATION_SAVED
        val metadata = TakimiMigrationJournal.Stage.METADATA_SAVED
        val before = listOf(initial)
        assertFalse(journal.validEntries(listOf(initial.copy(destinationRevision = 0L))))
        check(journal.nextCheckpoint(before, initial, destination) == null)
        check(journal.nextCheckpoint(before, initial, destination, -1L) == null)
        val saved = checkNotNull(journal.nextCheckpoint(before, initial, destination, 19L))
        check(saved.single().destinationRevision == 19L)
        check(journal.nextCheckpoint(saved, saved.single(), metadata, 20L) == null)
        val advanced = checkNotNull(journal.nextCheckpoint(saved, saved.single(), metadata))
        check(advanced.single().destinationRevision == 19L)
        check(journal.validEntries(advanced))
        check(journal.validEntries(listOf(advanced.single().copy(destinationRevision = null))))
        assertFalse(journal.validEntries(listOf(advanced.single().copy(destinationRevision = -1L))))
    }
    // KMK <--
}
