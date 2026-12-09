package mihon.domain.migration.usecases

internal object MigrationRecoveryPolicy {
    enum class Action { KEEP_PENDING, FINISH, RETAIN_BOTH, RESTORE_ORIGINAL }

    fun action(
        entry: TakimiMigrationJournal.Entry,
        originalFavorite: Boolean,
        originalDateAdded: Long,
        destinationFavorite: Boolean,
        destinationDateAdded: Long,
    ): Action {
        val unchangedOriginal = originalFavorite == entry.originalFavorite &&
            originalDateAdded == entry.originalDateAdded
        val removedOriginal = entry.replace && entry.originalFavorite && !originalFavorite && originalDateAdded == 0L
        val destinationStaged = destinationFavorite &&
            (entry.destinationDateAddedAfter == null || destinationDateAdded == entry.destinationDateAddedAfter)
        val destinationUnchanged = entry.destinationFavoriteBefore == null ||
            (
                destinationFavorite == entry.destinationFavoriteBefore &&
                    destinationDateAdded == entry.destinationDateAddedBefore
                )

        return when (entry.stage) {
            TakimiMigrationJournal.Stage.PREPARING ->
                if (unchangedOriginal && (destinationUnchanged || destinationStaged)) Action.RETAIN_BOTH else Action.KEEP_PENDING
            TakimiMigrationJournal.Stage.DESTINATION_SAVED,
            TakimiMigrationJournal.Stage.METADATA_SAVED,
            ->
                if (unchangedOriginal && destinationStaged) Action.RETAIN_BOTH else Action.KEEP_PENDING
            TakimiMigrationJournal.Stage.BRIDGE_SAVED -> when {
                !destinationStaged -> Action.KEEP_PENDING
                unchangedOriginal -> Action.RETAIN_BOTH
                removedOriginal -> Action.RESTORE_ORIGINAL
                else -> Action.KEEP_PENDING
            }
            TakimiMigrationJournal.Stage.ORIGINAL_REMOVED ->
                if (destinationStaged && (if (entry.replace) removedOriginal else unchangedOriginal)) {
                    Action.FINISH
                } else {
                    Action.KEEP_PENDING
                }
        }
    }

    // KMK -->
    /** Compare the observed ownership, not just a repeated recovery action. */
    fun matchesObservedOwnership(
        expectedOriginal: MigrationLibraryStamp,
        expectedDestination: MigrationLibraryStamp,
        liveOriginal: MigrationLibraryStamp,
        liveDestination: MigrationLibraryStamp,
    ): Boolean = expectedOriginal == liveOriginal && expectedDestination == liveDestination
    // KMK <--

    /** A bridge move is only possible after the metadata checkpoint was persisted. */
    fun mayHaveMovedBridge(entry: TakimiMigrationJournal.Entry): Boolean =
        entry.replace && entry.stage in setOf(
            TakimiMigrationJournal.Stage.METADATA_SAVED,
            TakimiMigrationJournal.Stage.BRIDGE_SAVED,
        )
}
