package mihon.domain.migration.usecases

internal object MigrationRecoveryPolicy {
    enum class Action { KEEP_PENDING, FINISH, RETAIN_BOTH, RESTORE_ORIGINAL }

    fun action(
        entry: TakimiMigrationJournal.Entry,
        originalFavorite: Boolean,
        originalDateAdded: Long,
        destinationFavorite: Boolean,
        destinationDateAdded: Long,
        // KMK -->
        originalRevision: Long? = null,
        destinationRevision: Long? = null,
        // KMK <--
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

        // KMK --> New replacements write the final checkpoint after the guarded SQL
        // change but before commit. A crash can leave either exact revision on disk.
        // A removal without the checkpoint belongs to someone else. Never undo it.
        // A remove/re-add on the staged destination can restore both clocks and dateAdded.
        // Never take a donor away from a subsequently edited destination on that evidence.
        // A completed replacement only verifies the graph. Reading the destination
        // after the commit can also increment its revision and must not block cleanup.
        if (unchangedOriginal && entry.originalBridge != null && mayHaveMovedBridge(entry) &&
            entry.destinationRevision != null && entry.destinationRevision != destinationRevision
        ) {
            return Action.KEEP_PENDING
        }
        val before = entry.originalRevision
        if (before != null && entry.replace) {
            if (entry.stage == TakimiMigrationJournal.Stage.ORIGINAL_REMOVED) {
                return when {
                    !destinationStaged -> Action.KEEP_PENDING
                    unchangedOriginal && originalRevision == before -> Action.RETAIN_BOTH
                    removedOriginal && originalRevision == before + 1L -> Action.FINISH
                    else -> Action.KEEP_PENDING
                }
            }
            if (removedOriginal || (entry.originalBridge != null && originalRevision != before)) return Action.KEEP_PENDING
        }
        // KMK <--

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
        // KMK --> A rolled-back SQL commit may also leave a moved bridge.
        entry.replace && when (entry.stage) {
            TakimiMigrationJournal.Stage.METADATA_SAVED, TakimiMigrationJournal.Stage.BRIDGE_SAVED -> true
            TakimiMigrationJournal.Stage.ORIGINAL_REMOVED -> entry.originalRevision != null
            else -> false
        }
    // KMK <--
}
