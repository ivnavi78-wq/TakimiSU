package eu.kanade.tachiyomi.data.backup.restore

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.TakimiMigrationJournal
import org.junit.jupiter.api.Test

class RestoreMutationGateTest {
    @Test
    fun `only an available empty journal permits restore`() {
        for (status in listOf(
            TakimiMigrationJournal.RecoveryStatus(false, null),
            TakimiMigrationJournal.RecoveryStatus(false, 0),
            TakimiMigrationJournal.RecoveryStatus(true, 1),
            TakimiMigrationJournal.RecoveryStatus(true, null),
        )) {
            check(!RestoreMutationGate.canRestore(status))
        }
        check(RestoreMutationGate.canRestore(TakimiMigrationJournal.RecoveryStatus(true, 0)))
    }

    @Test
    fun `migration cannot enter while backup gate is held`() = runBlocking {
        val gate = RestoreMutationGate.mutex
        gate.lock()
        try {
            val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
                MigrateMangaUseCase.withMigrationLocks { error("Backup gate was bypassed") }
            }
            check(!MigrateMangaUseCase.migrationLock.isLocked)
            waiting.cancelAndJoin()
            check(gate.isLocked)
        } finally {
            gate.unlock()
        }
        withTimeout(5000) {
            MigrateMangaUseCase.withMigrationLocks {
                check(gate.isLocked && MigrateMangaUseCase.migrationLock.isLocked)
            }
        }
        check(!gate.isLocked && !MigrateMangaUseCase.migrationLock.isLocked)
    }

    @Test
    fun `cancellation waiting for migration mutex releases outer backup gate`() = runBlocking {
        val lock = MigrateMangaUseCase.migrationLock
        lock.lock()
        try {
            val waiting = launch(start = CoroutineStart.UNDISPATCHED) {
                MigrateMangaUseCase.withMigrationLocks { error("Migration mutex was bypassed") }
            }
            check(RestoreMutationGate.mutex.isLocked)
            waiting.cancelAndJoin()
            check(!RestoreMutationGate.mutex.isLocked)
            check(lock.isLocked)
        } finally {
            lock.unlock()
        }
    }
}
