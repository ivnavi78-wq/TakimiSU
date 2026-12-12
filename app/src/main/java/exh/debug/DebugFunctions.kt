package exh.debug

import android.app.Application
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.source.AndroidSourceManager
import eu.kanade.tachiyomi.util.system.workManager
import exh.eh.EHentaiUpdateWorker
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import exh.source.NHENTAI_SOURCE_ID
import exh.source.nHentaiSourceIds
import exh.util.ThrottleManager
import exh.util.jobScheduler
import kotlinx.coroutines.guava.await
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import mihon.core.migration.MigrationContext
import mihon.core.migration.MigrationJobFactory
import mihon.core.migration.MigrationStrategyFactory
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.manga.interactor.GetAllManga
import tachiyomi.domain.manga.interactor.GetExhFavoriteMangaWithMetadata
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.interactor.GetSearchMetadata
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.injectLazy
import java.util.UUID

// KMK --> Directly called by the reviewed command list.
internal object DebugFunctions {
    private val app: Application by injectLazy()
    private val handler: DatabaseHandler by injectLazy()
    private val sourceManager: SourceManager by injectLazy()
    private val updateMangaFromRemote: UpdateMangaFromRemote by injectLazy()
    private val getFavorites: GetFavorites by injectLazy()
    private val getFlatMetadataById: GetFlatMetadataById by injectLazy()
    private val insertFlatMetadata: InsertFlatMetadata by injectLazy()
    private val getExhFavoriteMangaWithMetadata: GetExhFavoriteMangaWithMetadata by injectLazy()
    private val getSearchMetadata: GetSearchMetadata by injectLazy()
    private val getAllManga: GetAllManga by injectLazy()

    suspend fun forceUpgradeMigration(): Boolean {
        val migrationContext = MigrationContext(dryrun = false)
        val migrationJobFactory = MigrationJobFactory(migrationContext, Migrator.scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory) {}
        val strategy = migrationStrategyFactory.create(1, BuildConfig.VERSION_CODE)
        return strategy(migrations).await()
    }

    suspend fun forceSetupJobs(): Boolean {
        val migrationContext = MigrationContext(dryrun = false)
        val migrationJobFactory = MigrationJobFactory(migrationContext, Migrator.scope)
        val migrationStrategyFactory = MigrationStrategyFactory(migrationJobFactory) {}
        val strategy = migrationStrategyFactory.create(0, BuildConfig.VERSION_CODE)
        return strategy(migrations).await()
    }

    suspend fun resetAgedFlagInExhManga() {
        getExhFavoriteMangaWithMetadata.await().forEach { manga ->
            val meta = getFlatMetadataById.await(manga.id)?.raise<EHentaiSearchMetadata>() ?: return@forEach
            // remove age flag
            meta.aged = false
            insertFlatMetadata.await(meta)
        }
    }

    private val throttleManager = ThrottleManager()

    fun getDelegatedSourceList(): String = AndroidSourceManager.currentDelegatedSources.map {
        it.value.sourceName + " : " + it.value.sourceId + " : " + it.value.factory
    }.joinToString(separator = "\n")

    suspend fun resetEHGalleriesForUpdater() {
        throttleManager.resetThrottle()
        val allManga = getExhFavoriteMangaWithMetadata.await()

        val eh = sourceManager.getOrStub(EH_SOURCE_ID)
        val ex = sourceManager.getOrStub(EXH_SOURCE_ID)

        allManga.forEach { manga ->
            throttleManager.throttle()

            updateMangaFromRemote(
                source = when (manga.source) {
                    EH_SOURCE_ID -> eh
                    EXH_SOURCE_ID -> ex
                    else -> return@forEach
                },
                manga = manga,
                fetchDetails = true,
                // KMK -->
                manualFetch = true,
                // KMK <--
            )
        }
    }

    suspend fun getEHMangaListWithAgedFlagInfo(): String {
        val result = getExhFavoriteMangaWithMetadata.await().mapNotNull { manga ->
            val meta = getFlatMetadataById.await(manga.id)?.raise<EHentaiSearchMetadata>()
            // KMK -->
            meta?.let { "Aged: ${meta.aged}\t-\tTitle: ${manga.title}" }
        }
        return (listOf("Count: ${result.size}") + result).joinToString(",\n")
        // KMK <--
    }

    suspend fun countAgedFlagInExhManga(): Int {
        return getExhFavoriteMangaWithMetadata.await()
            .count { manga ->
                val meta = getFlatMetadataById.await(manga.id)
                    ?.raise<EHentaiSearchMetadata>()
                    ?: return@count false
                meta.aged
            }
    }

    suspend fun addAllMangaInDatabaseToLibrary() {
        handler.await { ehQueries.addAllMangaInDatabaseToLibrary() }
    }

    suspend fun countMangaInDatabaseInLibrary() = getFavorites.await().size

    suspend fun countMangaInDatabaseNotInLibrary() = getAllManga.await().count { !it.favorite }

    suspend fun countMangaInDatabase() = getAllManga.await().size

    suspend fun countMetadataInDatabase() = getSearchMetadata.await().size

    suspend fun countMangaInLibraryWithMissingMetadata(): Int {
        val known = getSearchMetadata.await().mapTo(hashSetOf()) { it.mangaId }
        return getFavorites.await().count { it.id !in known }
    }

    suspend fun clearSavedSearches() = handler.await { saved_searchQueries.deleteAll() }

    fun listAllSources() = sourceManager.getAll().joinToString("\n") {
        "${it.id}: ${it.name} (${it.lang.uppercase()})"
    }

    fun listAllSourcesClassName() = sourceManager.getAll().joinToString("\n") {
        "${it::class.qualifiedName}: ${it.name} (${it.lang.uppercase()})"
    }

    fun listVisibleSources() = sourceManager.getVisibleSources().joinToString("\n") {
        "${it.id}: ${it.name} (${it.lang.uppercase()})"
    }

    fun listAllHttpSources() = sourceManager.getOnlineSources().joinToString("\n") {
        "${it.id}: ${it.name} (${it.lang.uppercase()})"
    }
    fun listVisibleHttpSources() = sourceManager.getVisibleOnlineSources().joinToString("\n") {
        "${it.id}: ${it.name} (${it.lang.uppercase()})"
    }

    suspend fun convertAllEhentaiGalleriesToExhentai() = convertSources(EH_SOURCE_ID, EXH_SOURCE_ID)

    suspend fun convertAllExhentaiGalleriesToEhentai() = convertSources(EXH_SOURCE_ID, EH_SOURCE_ID)

    fun testLaunchEhentaiBackgroundUpdater() {
        EHentaiUpdateWorker.launchBackgroundTest(app)
    }

    fun rescheduleEhentaiBackgroundUpdater() {
        EHentaiUpdateWorker.scheduleBackground(app)
    }

    suspend fun listScheduledJobs() = app.jobScheduler.allPendingJobs.map { j ->
        val info = j.extras.getString("EXTRA_WORK_SPEC_ID")?.let {
            app.workManager.getWorkInfoById(UUID.fromString(it)).await()
        }

        if (info != null) {
            """
            {
                id: ${info.id},
                isPeriodic: ${j.extras.getBoolean("EXTRA_IS_PERIODIC")},
                state: ${info.state.name},
                tags: [
                    ${info.tags.joinToString(separator = ",\n                    ")}
                ],
            }
            """.trimIndent()
        } else {
            """
            {
                info: ${j.id},
                isPeriodic: ${j.isPeriodic},
                isPersisted: ${j.isPersisted},
                intervalMillis: ${j.intervalMillis},
            }
            """.trimIndent()
        }
    }.joinToString(",\n")

    fun cancelAllScheduledJobs() = app.jobScheduler.cancelAll()

    private suspend fun convertSources(from: Long, to: Long) {
        handler.await { ehQueries.migrateSource(to, from) }
    }

    suspend fun fixReaderViewerBackupBug() {
        handler.await { ehQueries.fixReaderViewerBackupBug() }
    }

    suspend fun resetReaderViewerForAllManga() {
        handler.await { ehQueries.resetReaderViewerForAllManga() }
    }

    suspend fun migrateLangNhentaiToMultiLangSource() {
        val sources = nHentaiSourceIds - NHENTAI_SOURCE_ID

        handler.await { ehQueries.migrateAllNhentaiToOtherLang(NHENTAI_SOURCE_ID, sources) }
    }

    fun exportProtobufScheme() = ProtoBufSchemaGenerator.generateSchemaText(Backup.serializer().descriptor)

    fun killSyncJobs() {
        SyncDataJob.stop(app)
    }

    fun killLibraryJobs() {
        LibraryUpdateJob.stop(app)
    }
}
// KMK <--
