package eu.kanade.tachiyomi.data.backup.restore

import kotlinx.coroutines.sync.Mutex
import mihon.domain.migration.usecases.TakimiMigrationJournal

/** Process-wide gate: backup, restore, sync and journaled library migration. */
internal object RestoreMutationGate {
    val mutex = Mutex()

    fun canRestore(status: TakimiMigrationJournal.RecoveryStatus): Boolean =
        status.available && status.pendingCount == 0

    /** Called while the operation gate is held, before the first restore mutation. */
    fun requireNoPendingMigration() {
        check(canRestore(TakimiMigrationJournal.recoveryStatus())) {
            "Migration recovery must be completed before restore"
        }
    }
}
