package mihon.domain.migration.usecases

import mihon.domain.migration.usecases.MigrationRecoveryPolicy.Action
import mihon.domain.migration.usecases.TakimiMigrationJournal.Stage
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MigrationRecoveryPolicyTest {
    private fun entry(stage: Stage, replace: Boolean = true) = TakimiMigrationJournal.Entry(
        original = TakimiMigrationJournal.Identity(1, 10, "/original"),
        destination = TakimiMigrationJournal.Identity(2, 20, "/destination"),
        replace = replace,
        flags = 0,
        originalDateAdded = 100,
        originalFavorite = true,
        stage = stage,
        operationId = "fixture",
        destinationFavoriteBefore = false,
        destinationDateAddedBefore = 0,
        destinationDateAddedAfter = 100,
    )

    @Test
    fun `preparing can retain both before or after destination write`() {
        val e = entry(Stage.PREPARING)
        assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(e, true, 100, false, 0))
        assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(e, true, 100, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, true, 100, true, 400))
    }

    @Test
    fun `early stages never restore removed original or roll back bridge`() {
        for (stage in listOf(Stage.PREPARING, Stage.DESTINATION_SAVED, Stage.METADATA_SAVED)) {
            assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(entry(stage), false, 0, true, 100))
        }
        check(!MigrationRecoveryPolicy.mayHaveMovedBridge(entry(Stage.PREPARING)))
        check(!MigrationRecoveryPolicy.mayHaveMovedBridge(entry(Stage.DESTINATION_SAVED)))
        check(MigrationRecoveryPolicy.mayHaveMovedBridge(entry(Stage.METADATA_SAVED)))
        check(MigrationRecoveryPolicy.mayHaveMovedBridge(entry(Stage.BRIDGE_SAVED)))
        check(!MigrationRecoveryPolicy.mayHaveMovedBridge(entry(Stage.BRIDGE_SAVED, replace = false)))
    }

    @Test
    fun `only compatible bridge checkpoint can restore removed original`() {
        val e = entry(Stage.BRIDGE_SAVED)
        assertEquals(Action.RESTORE_ORIGINAL, MigrationRecoveryPolicy.action(e, false, 0, true, 100))
        assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(e, true, 100, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, false, 50, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, false, 0, true, 200))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, false, 0, false, 0))
    }

    @Test
    fun `committed removal is cleanup only and later edits remain pending`() {
        val e = entry(Stage.ORIGINAL_REMOVED)
        assertEquals(Action.FINISH, MigrationRecoveryPolicy.action(e, false, 0, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, true, 100, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, false, 0, true, 300))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(e, false, 0, false, 0))
    }

    // KMK -->
    @Test
    fun `recovery rejects changed favorite event even when action is unchanged`() {
        val original = MigrationLibraryStamp(1, 10, "/original", false, 0, 20)
        val destination = MigrationLibraryStamp(2, 20, "/destination", true, 100, 10)
        val edited = original.copy(favoriteModifiedAt = 30)
        assertEquals(Action.RESTORE_ORIGINAL, MigrationRecoveryPolicy.action(entry(Stage.BRIDGE_SAVED), false, 0, true, 100))
        check(!MigrationRecoveryPolicy.matchesObservedOwnership(original, destination, edited, destination))
        check(!MigrationRecoveryPolicy.matchesObservedOwnership(original, destination, original, destination.copy(favoriteModifiedAt = 11)))
        check(MigrationRecoveryPolicy.matchesObservedOwnership(original, destination, original.copy(), destination.copy()))
    }

    @Test
    fun `verified removal before SQL commit distinguishes rollback from user edits and old checkpoints`() {
        val bridge = entry(Stage.BRIDGE_SAVED).copy(originalRevision = 12)
        val final = bridge.copy(stage = Stage.ORIGINAL_REMOVED)
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(bridge, false, 0, true, 100, 13))
        assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(final, true, 100, true, 100, 12))
        assertEquals(Action.FINISH, MigrationRecoveryPolicy.action(final, false, 0, true, 100, 13))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(final, true, 100, true, 100, 14))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(final, false, 0, true, 100, 15))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(final, true, 100, false, 0, 12))
        check(MigrationRecoveryPolicy.mayHaveMovedBridge(final))
        check(!MigrationRecoveryPolicy.mayHaveMovedBridge(final.copy(originalRevision = null)))
    }

    @Test
    fun `after restoring original only the newly saved ownership is accepted`() {
        val original = MigrationLibraryStamp(1, 10, "/original", false, 0, 20)
        val destination = MigrationLibraryStamp(2, 20, "/destination", true, 100, 10)
        val restored = original.copy(favorite = true, dateAdded = 100, favoriteModifiedAt = 30)
        check(MigrationRecoveryPolicy.matchesObservedOwnership(restored, destination, restored, destination))
        check(!MigrationRecoveryPolicy.matchesObservedOwnership(restored, destination, original, destination))
        check(!MigrationRecoveryPolicy.matchesObservedOwnership(restored, destination, restored, destination.copy(url = "/other")))
    }
    // KMK <--

    @Test
    fun `copy operation never readds original and legacy entries remain readable`() {
        val copy = entry(Stage.ORIGINAL_REMOVED, replace = false)
        assertEquals(Action.FINISH, MigrationRecoveryPolicy.action(copy, true, 100, true, 100))
        assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(copy, false, 0, true, 100))
        val legacy = entry(Stage.BRIDGE_SAVED).copy(
            operationId = "",
            destinationFavoriteBefore = null,
            destinationDateAddedBefore = null,
            destinationDateAddedAfter = null,
        )
        assertEquals(Action.RESTORE_ORIGINAL, MigrationRecoveryPolicy.action(legacy, false, 0, true, 400))
    }

    // KMK -->
    @Test
    fun `a later destination event must not move a donor away from a readded title`() {
        val donor = eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink(1, 3, 30, "test", "/donor", 4.0)
        for (stage in listOf(Stage.METADATA_SAVED, Stage.BRIDGE_SAVED, Stage.ORIGINAL_REMOVED)) {
            val checkpoint = entry(stage).copy(originalBridge = donor, originalRevision = 5L, destinationRevision = 9L)
            assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(checkpoint, true, 100, true, 100, 5L, 9L))
            for (changed in listOf(7L, 11L, null)) {
                assertEquals(Action.KEEP_PENDING, MigrationRecoveryPolicy.action(checkpoint, true, 100, true, 100, 5L, changed))
            }
            if (stage == Stage.ORIGINAL_REMOVED) {
                assertEquals(Action.FINISH, MigrationRecoveryPolicy.action(checkpoint, false, 0, true, 100, 6L, 12L))
            }
            val legacy = checkpoint.copy(destinationRevision = null)
            assertEquals(Action.RETAIN_BOTH, MigrationRecoveryPolicy.action(legacy, true, 100, true, 100, 5L, 11L))
        }
    }
    // KMK <--
}
