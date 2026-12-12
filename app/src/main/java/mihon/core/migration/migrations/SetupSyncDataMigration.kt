package mihon.core.migration.migrations

import android.app.Application
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SetupSyncDataMigration : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean {
        val context = migrationContext.get<Application>() ?: return false
        // KMK -->
        val syncPreferences = Injekt.get<SyncPreferences>()
        // A previously configured build may have left periodic work to cancel.
        if (syncPreferences.syncService().get() != SyncManager.SyncService.NONE.value) {
            SyncDataJob.setupTask(context)
        }
        // KMK <--
        return true
    }
}
