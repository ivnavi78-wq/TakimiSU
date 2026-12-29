package eu.kanade.tachiyomi.data.sync

import android.content.Context
import eu.kanade.domain.sync.SyncConnectionGeneration
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BackupPreferencePolicy
import eu.kanade.tachiyomi.data.backup.LocalHistoryResetPolicy
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CustomMetadataPolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.RestoreConflictPolicy
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.data.sync.service.SyncApplyPolicy
import eu.kanade.tachiyomi.data.sync.service.SyncChapterIdentityPolicy
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncNoOpPolicy
import eu.kanade.tachiyomi.data.sync.service.SyncSnapshotPolicy
import eu.kanade.tachiyomi.data.sync.service.SyncYomiSyncService
import eu.kanade.tachiyomi.data.sync.service.WebDavSyncService
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat
import mihon.core.common.extensions.JsonObjectEmptyBytes
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.GetSyncChapterComparisonByMangaId
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.category.ensureLegacyCategoryIdentities
import tachiyomi.data.manga.MangaMapper.mapManga
import tachiyomi.data.track.TrackMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.model.Track
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Date
import kotlin.system.measureTimeMillis

/**
 * A manager to handle synchronization tasks in the app, such as updating
 * sync preferences and performing synchronization with a remote server.
 *
 * @property context The application context.
 */
class SyncManager(
    private val context: Context,
    private val handler: DatabaseHandler = Injekt.get(),
    private val syncPreferences: SyncPreferences = Injekt.get(),
    private var json: Json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    },
    private val getCategories: GetCategories = Injekt.get(),
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
) {
    private val backupCreator: BackupCreator = BackupCreator(context, false)
    private val notifier: SyncNotifier = SyncNotifier(context)

    enum class SyncService(val value: Int) {
        NONE(0),
        SYNCYOMI(1),
        GOOGLE_DRIVE(2),
        // KMK -->
        WEB_DAV(3),
        // KMK <--
        ;

        companion object {
            fun fromInt(value: Int) = entries.firstOrNull { it.value == value } ?: NONE
        }
    }

    /**
     * Syncs data with a sync service.
     *
     * This function retrieves local data (favorites, manga, extensions, and categories)
     * from the database using the BackupManager, then synchronizes the data with a sync service.
     */
    suspend fun syncData() {
        syncData { }
    }

    // KMK -->
    internal data class SyncResult(val deferredHistory: Int, val conflictTitles: Int, val duplicateRows: Int, val favoriteConflicts: Int)
    internal suspend fun syncData(onStage: (SyncStage) -> Unit): SyncResult {
        // KMK <--
        onStage(SyncStage.LOCAL_SNAPSHOT)
        // Reset isSyncing in case it was left over or failed syncing during restore.
        handler.await(inTransaction = true) {
            mangasQueries.resetIsSyncing()
            chaptersQueries.resetIsSyncing()
        }

        val syncOptions = syncPreferences.getSyncSettings()
        val includeRead = if (syncOptions.readEntries) 1L else 0L
        val selectedService = syncPreferences.syncService().get()
        val selectedGeneration = SyncConnectionGeneration.current()
        withIOContext { syncPreferences.migrateConnectionSecrets(selectedService) }
        val selectedConnection = syncPreferences.connectionIdentity(selectedService)
        fun requireCurrentSelection() {
            check(
                SyncConnectionGeneration.current() == selectedGeneration &&
                    syncPreferences.getSyncSettings() == syncOptions &&
                    syncPreferences.syncService().get() == selectedService &&
                    syncPreferences.connectionIdentity(selectedService) == selectedConnection,
            ) {
                "Sync settings or connection changed; retry required"
            }
        }
        // Take a short DB snapshot, never hold its transaction across network calls.
        // KMK -->
        // Reuse the exported objects. Never hold a second copy of all chapters for the guard.
        val categoryIdentities = if (syncOptions.categories) {
            handler.await(inTransaction = true) {
                ensureLegacyCategoryIdentities()
                category_identityQueries.getIdentities().executeAsList()
            }
        } else {
            emptyList()
        }
        val chapterExports = mutableMapOf<Long, List<BackupChapter>>()
        suspend fun readLocalState(expected: List<List<*>>? = null, verifyChapters: Boolean = false): List<List<*>> = handler.await(inTransaction = true) {
            if (syncOptions.categories) {
                check(category_identityQueries.getIdentities().executeAsList() == categoryIdentities) {
                    "Local sync state changed; retry required"
                }
            }
            val readers: List<() -> List<*>> = listOf(
                {
                    if (syncOptions.libraryEntries) mangasQueries.getSyncMangaState(includeRead).executeAsList() else emptyList()
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.chapters) {
                        mangasQueries.getSyncChapterStructure(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.history) {
                        mangasQueries.getSyncHistoryState(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.history) {
                        mangasQueries.getSyncReadingSessionState(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.tracking) {
                        mangasQueries.getSyncTrackerState(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.categories) categoriesQueries.getCategories().executeAsList() else emptyList()
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.categories) {
                        mangasQueries.getSyncCategoryLinks(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.categories) {
                        sync_linksQueries.getSelectedCategoryLinks(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
                {
                    if (syncOptions.libraryEntries && syncOptions.tracking) {
                        sync_linksQueries.getSelectedTrackLinks(includeRead).executeAsList()
                    } else {
                        emptyList()
                    }
                },
            )
            if (expected == null) {
                readers.map { it() }
            } else {
                // Fail early and release each transient result before reading the next
                // section; retain the original exact comparisons and transaction.
                check(expected.size == readers.size)
                readers.forEachIndexed { index, read ->
                    currentCoroutineContext().ensureActive()
                    check(read() == expected[index]) { "Local sync state changed; retry required" }
                }
                if (verifyChapters) requireChapterExports(chapterExports.keys, chapterExports)
                emptyList()
            }
        }
        // KMK <--

        val localState = readLocalState()
        val databaseManga = if (syncOptions.libraryEntries) getAllMangaThatNeedsSync(includeRead) else emptyList()
        fun readCustomState(ids: List<Long>): Map<Long, CustomMangaInfo?> =
            ids.associateWith { getCustomMangaInfo.getRevisionStrict(it) }
        val customIds = if (syncOptions.libraryEntries && syncOptions.customInfo) databaseManga.map { it.id } else emptyList()
        val localCustomState = readCustomState(customIds)
        suspend fun requireUnchangedLocalState(verifyChapters: Boolean = true) {
            requireCurrentSelection()
            currentCoroutineContext().ensureActive()
            readLocalState(localState, verifyChapters)
            check(readCustomState(customIds) == localCustomState) { "Local custom metadata changed; retry required" }
            currentCoroutineContext().ensureActive()
            requireCurrentSelection()
        }

        val backupOptions = BackupOptions(
            libraryEntries = syncOptions.libraryEntries,
            categories = syncOptions.categories,
            chapters = syncOptions.chapters,
            tracking = syncOptions.tracking,
            history = syncOptions.history,
            extensionStores = syncOptions.extensionStores,
            appSettings = syncOptions.appSettings,
            sourceSettings = syncOptions.sourceSettings,
            privateSettings = syncOptions.privateSettings,

            // SY -->
            customInfo = syncOptions.customInfo,
            readEntries = syncOptions.readEntries,
            savedSearchesFeeds = syncOptions.savedSearchesFeeds,
            // SY <--
        )

        logcat(LogPriority.DEBUG) { "Begin create backup" }
        // KMK -->
        val localEntries = backupCreator.backupMangas(databaseManga, backupOptions, forSync = true)
        SyncSnapshotPolicy.requireUniqueManga(localEntries)
        if (syncOptions.chapters && localEntries.isNotEmpty()) {
            val ids = databaseManga.associate { (it.source to it.url) to it.id }
            for (entry in localEntries) chapterExports[ids.getValue(entry.source to entry.url)] = entry.chapters
        }
        val conflicts = localEntries.mapNotNull { entry ->
            val duplicates = SyncSnapshotPolicy.duplicateChapterRows(entry)
            if (duplicates > 0) (entry.source to entry.url) to duplicates else null
        }.toMap().toMutableMap()
        var favoriteConflicts = 0
        fun finish(deferredHistory: Int): SyncResult {
            if (deferredHistory == 0 && conflicts.isEmpty()) {
                syncPreferences.lastSyncTimestamp().set(Date().time)
                notifier.showSyncSuccess()
            } else {
                val titles = localEntries.asSequence().filter { (it.source to it.url) in conflicts }.take(7).map { it.title.take(80) }.toList()
                notifier.showSyncPartial(deferredHistory, conflicts.size - favoriteConflicts, favoriteConflicts, titles)
            }
            return SyncResult(deferredHistory, conflicts.size, conflicts.values.sum(), favoriteConflicts)
        }
        // KMK <--
        // KMK -->
        // Chapters can be excluded while history still references a shared URL.
        // Check only those titles against all local siblings; do not add chapters to the payload.
        val historyOnlyEntries = if (syncOptions.history && !syncOptions.chapters) {
            val idsByIdentity = databaseManga.associate { (it.source to it.url) to it.id }
            localEntries.filter { manga -> manga.history.any { it.chapterIdentity != null } }
                .map { manga -> idsByIdentity.getValue(manga.source to manga.url) to manga }
        } else {
            emptyList()
        }
        val originalHistoryConflicts = historyOnlyConflicts(historyOnlyEntries)
        conflicts.putAll(originalHistoryConflicts)
        val backupManga = SyncSnapshotPolicy.withoutConflicts(localEntries, conflicts.keys)
        // KMK <--
        val backup = Backup(
            backupManga = backupManga,
            backupCategories = backupCreator.backupCategories(backupOptions),
            // KMK -->
            categoryRemovals = categoryIdentities.filter { it.category_id == null }.map {
                BackupCategoryRemoval(it.sync_key, it.revision)
            },
            // KMK <--
            backupSources = backupCreator.backupSources(backupManga),
            backupPreferences = backupCreator.backupAppPreferences(backupOptions, forSync = true),
            backupSourcePreferences = backupCreator.backupSourcePreferences(backupOptions),
            backupExtensionStores = backupCreator.backupExtensionStores(backupOptions),

            // SY -->
            backupSavedSearches = backupCreator.backupSavedSearches(backupOptions),
            // SY <--

            // KMK -->
            backupFeeds = backupCreator.backupFeeds(backupOptions),
            // KMK <--
        )
        SyncSnapshotPolicy.validate(backup)
        currentCoroutineContext().ensureActive()
        logcat(LogPriority.DEBUG) { "End create backup" }

        // KMK --> No device identifier is needed for conditional writes.
        val syncData = SyncData(backup = backup)
        // KMK <--

        // Handle sync based on the selected service
        val syncService = when (val syncService = SyncService.fromInt(selectedService)) {
            SyncService.SYNCYOMI -> {
                SyncYomiSyncService(
                    context,
                    json,
                    syncPreferences,
                    notifier,
                )
            }

            SyncService.GOOGLE_DRIVE -> {
                GoogleDriveSyncService(context, json, syncPreferences)
            }

            // KMK -->
            SyncService.WEB_DAV -> {
                WebDavSyncService(context, json, syncPreferences, notifier)
            }
            // KMK <--

            else -> {
                logcat(LogPriority.ERROR) { "Invalid sync service type: $syncService" }
                null
            }
        }

        onStage(SyncStage.REMOTE_EXCHANGE)
        requireCurrentSelection()
        val remoteBackup = syncService?.doSync(syncData, beforeUpload = {
            onStage(SyncStage.PRE_UPLOAD_CHECK)
            requireUnchangedLocalState()
            // KMK -->
            check(historyOnlyConflicts(historyOnlyEntries) == originalHistoryConflicts) { "Local history owners changed during sync" }
            // KMK <--
            onStage(SyncStage.REMOTE_EXCHANGE)
        })

        checkNotNull(remoteBackup) { "Sync exchange did not complete" }
        // KMK -->
        conflicts.putAll(checkNotNull(syncService).chapterConflicts)
        favoriteConflicts = syncService.favoriteConflicts.size
        for (key in syncService.favoriteConflicts) conflicts[key] = 0
        // KMK <--
        // A successful upload is not permission to overwrite changes made during it.
        onStage(SyncStage.POST_UPLOAD_CHECK)
        requireUnchangedLocalState()

        if (remoteBackup === syncData.backup) {
            // nothing changed
            logcat(LogPriority.DEBUG) { "Skip restore due to remote was overwrite from local" }
            return finish(0)
        }

        onStage(SyncStage.PREPARE_RESTORE)
        // The merged snapshot must be applied locally, even on a first sync or settings-only sync.
        val applyLocalManga = if (syncOptions.libraryEntries) {
            getIncomingMangaFromDB(remoteBackup.backupManga).groupBy { it.source to it.url }
        } else {
            emptyMap()
        }
        // KMK --> Project just the category transaction. Renaming a shelf never rewrites all of its titles.
        val incomingNames = remoteBackup.backupCategories.associate { it.syncKey to it.name }
        val deletedKeys = remoteBackup.categoryRemovals.mapTo(HashSet()) { it.syncKey }
        val projectedNames = mutableMapOf<Long, String>()
        val removedIds = mutableSetOf<Long>()
        for (identity in categoryIdentities) {
            val id = identity.category_id ?: continue
            if (identity.sync_key in deletedKeys) removedIds.add(id)
            incomingNames[identity.sync_key]?.let { projectedNames[id] = it }
        }
        // KMK <--
        val (filteredFavorites, nonFavorites) = if (syncOptions.libraryEntries) {
            // KMK --> Omitted local owners may be present in the cloud, including as tombstones.
            val applicable = if (conflicts.isEmpty()) {
                remoteBackup
            } else {
                remoteBackup.copy(
                    backupManga = SyncSnapshotPolicy.withoutConflicts(remoteBackup.backupManga, conflicts.keys),
                )
            }
            filterFavoritesAndNonFavorites(
                applicable,
                syncOptions,
                applyLocalManga,
                backupManga.associateBy { it.source to it.url },
                projectedNames,
                removedIds,
            )
            // KMK <--
        } else {
            emptyList<BackupManga>() to emptyList()
        }

        // KMK -->
        val existingRestoreIds = filteredFavorites.mapNotNull { incoming ->
            SyncSnapshotPolicy.uniqueMatch(applyLocalManga[incoming.source to incoming.url])?.id
        }.distinct()
        val expectedCustomInfo = if (syncOptions.customInfo) {
            readCustomState(existingRestoreIds)
        } else {
            emptyMap()
        }
        val mergedOwners = filteredFavorites.filter { it.mergedMangaReferences.isNotEmpty() }
            .mapNotNull { applyLocalManga[it.source to it.url]?.singleOrNull()?.id }.toSet()
        val metadataOwners = filteredFavorites.filter { it.flatMetadata != null }
            .mapNotNull { applyLocalManga[it.source to it.url]?.singleOrNull()?.id }.toSet()
        val excludedOwners = filteredFavorites.filter { it.excludedScanlators.isNotEmpty() }
            .mapNotNull { applyLocalManga[it.source to it.url]?.singleOrNull()?.id }.toSet()
        // Read the same selected dependent rows in bounded batches and in each
        // individual restore transaction. Missing rows are explicit empty lists.
        suspend fun readDependentState(mangaIds: List<Long>): Map<Long, List<List<*>>> =
            handler.await(inTransaction = true) {
                val history = if (syncOptions.history) {
                    historyQueries.getSyncHistoryByMangaIds(mangaIds).executeAsList().groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                val sessions = if (syncOptions.history) {
                    historyQueries.getSyncSessionsByMangaIds(mangaIds).executeAsList().groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                val tracks = if (syncOptions.tracking) {
                    manga_syncQueries.getTracksByMangaIds(mangaIds).executeAsList().groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                val categories = if (syncOptions.categories) {
                    categoriesQueries.getSyncCategoryIdsByMangaIds(mangaIds).executeAsList().filterNot { it.category_id in removedIds }.groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                val categoryLinks = if (syncOptions.categories) {
                    sync_linksQueries.getCategoryLinks(mangaIds).executeAsList().filterNot { it.category_id in removedIds }.groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                val trackLinks = if (syncOptions.tracking) {
                    sync_linksQueries.getTrackLinks(mangaIds).executeAsList().groupBy { it.manga_id }
                } else {
                    emptyMap()
                }
                // A non-library owner may be restored although it was absent from our upload.
                val hidden = if (syncOptions.chapters) mangaIds.filterNot { it in chapterExports } else emptyList()
                val chapters = if (hidden.isEmpty()) {
                    emptyMap()
                } else {
                    chaptersQueries.getBackupChaptersByMangaIds(hidden).executeAsList().groupBy { it.manga_id }
                }
                val exclusions = mangaIds.filter { it in excludedOwners }.takeIf { it.isNotEmpty() }?.let {
                    excluded_scanlatorsQueries.getBackupExcludedScanlatorsByMangaIds(it).executeAsList().groupBy { row -> row.manga_id }
                }.orEmpty()
                val merges = mangaIds.filter { it in mergedOwners }.takeIf { it.isNotEmpty() }?.let {
                    mergedQueries.getBackupReferencesByMergeIds(it).executeAsList().groupBy { row -> row.merge_id }
                }.orEmpty()
                // Existing metadata is never overwritten. Only an absent owner can be created.
                val metadata = mangaIds.filter { it in metadataOwners }.takeIf { it.isNotEmpty() }?.let {
                    search_metadataQueries.getBackupMetadataByMangaIds(it).executeAsList().groupBy { row -> row.manga_id }
                }.orEmpty()
                mangaIds.associateWith { id ->
                    listOf(
                        chapters[id].orEmpty(),
                        exclusions[id].orEmpty(),
                        merges[id].orEmpty(),
                        metadata[id].orEmpty(),
                        history[id].orEmpty().sortedBy { it.chapter_id },
                        sessions[id].orEmpty().sortedBy { it.session_id },
                        tracks[id].orEmpty().sortedBy { it.sync_id },
                        categories[id].orEmpty().map { it.category_id }.sorted(),
                        categoryLinks[id].orEmpty(),
                        trackLinks[id].orEmpty(),
                    )
                }
            }
        val hasHiddenChapters = syncOptions.chapters && existingRestoreIds.any { it !in chapterExports }
        val guardDependentRows = syncOptions.history || syncOptions.tracking || syncOptions.categories || hasHiddenChapters ||
            mergedOwners.isNotEmpty() || metadataOwners.isNotEmpty() || excludedOwners.isNotEmpty()
        val expectedDependentState = mutableMapOf<Long, List<List<*>>>()
        if (guardDependentRows) {
            // Stay well below the SQLite variable limit on older Android devices.
            for (ids in existingRestoreIds.chunked(if (hasHiddenChapters) 32 else 400)) {
                currentCoroutineContext().ensureActive()
                expectedDependentState.putAll(readDependentState(ids))
            }
        }
        // KMK <--

        val newSyncData = backup.copy(
            // KMK -->
            backupManga = filteredFavorites.onEach { it.dropPartsNotSynced(syncOptions) },
            // KMK <--
            backupCategories = remoteBackup.backupCategories,
            backupSources = remoteBackup.backupSources,
            // KMK -->
            categoryRemovals = if (syncOptions.categories) remoteBackup.categoryRemovals else emptyList(),
            // The remote device may sync private settings even when this one doesn't
            backupPreferences = remoteBackup.backupPreferences.filter { BackupPreferencePolicy.allowApp(it.key, syncOptions.privateSettings, forSync = true) },
            backupSourcePreferences = remoteBackup.backupSourcePreferences.map {
                it.copy(prefs = it.prefs.filter { pref -> BackupPreferencePolicy.allowSource(pref, syncOptions.privateSettings) })
            },
            // KMK <--
            backupExtensionStores = remoteBackup.backupExtensionStores,

            // SY -->
            backupSavedSearches = remoteBackup.backupSavedSearches,
            // SY <--

            // KMK -->
            backupFeeds = remoteBackup.backupFeeds,
            // KMK <--
        )

        // KMK --> The full export was checked after upload. Recheck each affected owner inside its write transaction.
        if (!syncOptions.categories) requireUnchangedLocalState(verifyChapters = false)
        // KMK <--
        val guardedMangaRestorer = MangaRestorer(isSync = true, beforeRestore = { incoming, actual ->
            currentCoroutineContext().ensureActive()
            requireCurrentSelection()
            val expected = SyncSnapshotPolicy.uniqueMatch(applyLocalManga[incoming.source to incoming.url])
            SyncApplyPolicy.requireUnchanged(expected, actual)
            // KMK -->
            if (actual != null && actual.id in chapterExports) {
                handler.await(true) { requireChapterExports(listOf(actual.id), chapterExports) }
            }
            if (actual != null && guardDependentRows) {
                check(readDependentState(listOf(actual.id)).getValue(actual.id) == expectedDependentState.getValue(actual.id)) {
                    "Local title details changed during sync apply; retry required"
                }
            }
            // KMK <--
            if (actual != null && syncOptions.customInfo) {
                check(getCustomMangaInfo.getRevisionStrict(actual.id) == expectedCustomInfo[actual.id]) {
                    "Local custom metadata changed during sync apply; retry required"
                }
            }
        }, expectedCustomInfo = { id -> expectedCustomInfo[id] })
        onStage(SyncStage.LOCAL_RESTORE)
        val restorer = BackupRestorer(
            context,
            BackupNotifier(context),
            isSync = true,
            mangaRestorer = guardedMangaRestorer,
            progressNotificationId = Notifications.ID_SYNC_PROGRESS,
            // KMK --> Validate links before applying any category cascades inside the same transaction.
            beforeCategoryApply = { requireUnchangedLocalState(verifyChapters = false) },
            // KMK <--
        )
        val failures = restorer.restore(
            newSyncData,
            RestoreOptions(
                libraryEntries = syncOptions.libraryEntries,
                categories = syncOptions.categories,
                appSettings = syncOptions.appSettings,
                extensionStores = syncOptions.extensionStores,
                sourceSettings = syncOptions.sourceSettings,
                savedSearchesFeeds = syncOptions.savedSearchesFeeds,
            ),
            notifyCompletion = false,
        )
        check(failures == 0) { "Local sync restore incomplete" }
        currentCoroutineContext().ensureActive()
        onStage(SyncStage.FINALIZE)
        // Apply explicit removals only after the other selected stages have completed.
        requireCurrentSelection()
        if (syncOptions.libraryEntries && nonFavorites.isNotEmpty()) updateNonFavorites(nonFavorites, applyLocalManga)
        currentCoroutineContext().ensureActive()
        requireCurrentSelection()
        // KMK -->
        return finish(restorer.syncDeferredHistoryRows)
        // KMK <--
    }

    // KMK -->
    /** Restrict the restore identity map to incoming keys, not the entire source cache. */
    private suspend fun getIncomingMangaFromDB(incoming: List<BackupManga>): List<Manga> =
        handler.await(inTransaction = true) {
            buildList {
                for ((source, entries) in incoming.groupBy { it.source }) {
                    for (urls in entries.map { it.url }.distinct().chunked(400)) {
                        currentCoroutineContext().ensureActive()
                        addAll(mangasQueries.getSyncMangasBySourceAndUrls(source, urls, ::mapManga).executeAsList())
                    }
                }
            }
        }
    // KMK <--

    private suspend fun getAllMangaThatNeedsSync(includeRead: Long): List<Manga> {
        return handler.awaitList { mangasQueries.getMangasForSync(includeRead, ::mapManga) }
    }

    // KMK -->
    private suspend fun historyOnlyConflicts(entries: List<Pair<Long, BackupManga>>): Map<Pair<Long, String>, Int> {
        val conflicts = mutableMapOf<Pair<Long, String>, Int>()
        for (batch in entries.chunked(32)) {
            currentCoroutineContext().ensureActive()
            val urls = batch.flatMap { it.second.history }.filter { it.chapterIdentity != null }.mapTo(HashSet()) { it.url }
            val actual = handler.await {
                chaptersQueries.getBackupChaptersByMangaIds(batch.map { it.first }).executeAsList()
                    .filter { it.url in urls }.groupBy({ it.manga_id }) {
                        SyncChapterIdentityPolicy.key(it.url, it.name, it.scanlator, it.chapter_number.toFloat(), urls)
                    }
            }
            for ((id, manga) in batch) {
                val count = SyncChapterIdentityPolicy.unresolvedHistoryCount(manga.history, actual[id].orEmpty())
                if (count > 0) conflicts[manga.source to manga.url] = count
            }
        }
        return conflicts
    }
    // KMK <--

    // KMK -->
    private data class FilterState(
        val categoryNames: Set<String> = emptySet(),
        val categoryLinks: Map<String, Pair<Long, Boolean>> = emptyMap(),
        val trackLinks: Set<BackupTrackLink> = emptySet(),
        val history: List<BackupHistory> = emptyList(),
        val tracks: List<Track> = emptyList(),
        val resetAt: Long = 0L,
        val resetByUniqueUrl: Map<String, Long> = emptyMap(),
    ) {
        fun visibleHistory(incoming: List<BackupHistory>): List<BackupHistory> {
            if (resetAt == 0L && resetByUniqueUrl.isEmpty()) return incoming
            return incoming.mapNotNull { row ->
                val chapterReset = if (row.chapterIdentity == null) resetByUniqueUrl[row.url] else null
                LocalHistoryResetPolicy.afterReset(row, maxOf(resetAt, chapterReset ?: 0L))
            }
        }
    }

    /** Only read sections that might affect a no-op decision; each batch is short-lived. */
    private suspend fun readFilterState(
        candidates: List<Pair<Manga, BackupManga>>,
        options: SyncSettings,
        projectedNames: Map<Long, String>,
        removedIds: Set<Long>,
    ): Map<Long, FilterState> = handler.await(inTransaction = true) {
        val sameVersion = candidates.filter { (local, remote) ->
            local.version == remote.version && local.favorite == remote.favorite
        }
        val ids = sameVersion.map { it.first.id }.distinct()
        if (ids.isEmpty()) return@await emptyMap()
        val names = if (options.categories) {
            categoriesQueries.getCategories().executeAsList()
                .filter { it.id != 0L && it.id !in removedIds }
                .associate { it.id to (projectedNames[it.id] ?: it.name) }
        } else {
            emptyMap()
        }
        val categoryLinks = if (options.categories) {
            sync_linksQueries.getCategoryLinks(ids).executeAsList().filterNot { it.category_id in removedIds }.groupBy { it.manga_id }
                .mapValues { (_, rows) -> rows.associate { names.getValue(it.category_id) to (it.revision to it.removed) } }
        } else {
            emptyMap()
        }
        val categoryNames = if (options.categories) {
            categoriesQueries.getSyncCategoryIdsByMangaIds(ids).executeAsList().groupBy({ it.manga_id }, { it.category_id })
                .mapValues { (_, links) -> links.mapNotNull(names::get).toSet() }
        } else {
            emptyMap()
        }
        // The history query joins the owning chapter and marks URLs shared by local siblings.
        // Its current rows can prove a unique URL is unchanged even when chapters aren't exported.
        val historyIds = if (options.history) {
            sameVersion.filter { it.second.history.isNotEmpty() }.map { it.first.id }.distinct()
        } else {
            emptyList()
        }
        val resetByTitle = mutableMapOf<Long, Long>()
        val resetByUrl = mutableMapOf<Long, MutableMap<String, Long>>()
        val history = if (historyIds.isNotEmpty()) {
            val global = requireNotNull(historyQueries.getGlobalHistoryResetAt().executeAsOne())
            val mangaResets = historyQueries.getMangaHistoryResetAt(historyIds).executeAsList().associate { it.manga_id to it.reset_at_millis }
            for (id in historyIds) resetByTitle[id] = maxOf(global, mangaResets[id] ?: 0L)
            val chapterResets = historyQueries.getChapterHistoryResetAt(historyIds).executeAsList().associate { it.chapter_id to it.reset_at_millis }
            val sessions = historyQueries.getSyncSessionsByMangaIds(historyIds).executeAsList().groupBy { it.chapter_id }
            historyQueries.getBackupHistoryByMangaIds(historyIds).executeAsList().groupBy { it.manga_id }
                .mapValues { (_, rows) ->
                    rows.map { row ->
                        // Shared URLs always keep full restore matching before applying a chapter-specific clear.
                        val cutoff = chapterResets[row.chapter_id]
                        if (cutoff != null && row.duplicate_url == 0L) {
                            resetByUrl.getOrPut(row.manga_id) { mutableMapOf() }[row.url] = cutoff
                        }
                        BackupHistory(
                            row.url,
                            row.last_read?.time ?: 0L,
                            row.time_read,
                            sessions[row.chapter_id].orEmpty().map {
                                BackupReadingSession(it.session_id, it.ended_at_millis, it.duration_millis)
                            },
                            // KMK -->
                            chapterIdentity = if (row.duplicate_url != 0L) {
                                BackupHistoryChapterIdentity(
                                    row.name,
                                    row.scanlator,
                                    row.chapter_number.toFloat(),
                                    row.date_fetch,
                                    row.date_upload,
                                    row.source_order,
                                )
                            } else {
                                null
                            },
                            // KMK <--
                        )
                    }
                }
        } else {
            emptyMap()
        }
        val trackIds = if (options.tracking) {
            sameVersion.filter { it.second.tracking.isNotEmpty() || it.second.trackLinks.isNotEmpty() }.map { it.first.id }.distinct()
        } else {
            emptyList()
        }
        val tracks = if (trackIds.isNotEmpty()) {
            manga_syncQueries.getTracksByMangaIds(trackIds, TrackMapper::mapTrack).executeAsList().groupBy { it.mangaId }
        } else {
            emptyMap()
        }
        val trackLinks = if (trackIds.isNotEmpty()) {
            sync_linksQueries.getTrackLinks(trackIds).executeAsList().groupBy({ it.manga_id }) {
                BackupTrackLink(it.sync_id, it.remote_id, it.revision, it.removed)
            }
        } else {
            emptyMap()
        }
        ids.associateWith { id ->
            FilterState(
                categoryNames[id].orEmpty(),
                categoryLinks[id].orEmpty(),
                trackLinks[id].orEmpty().toSet(),
                history[id].orEmpty(),
                tracks[id].orEmpty(),
                resetByTitle[id] ?: 0L,
                resetByUrl[id].orEmpty(),
            )
        }
    }
    // KMK <--

    private suspend fun isMangaDifferent(
        localManga: Manga,
        remoteManga: BackupManga,
        categoriesByOrder: Map<Long, BackupCategory>,
        syncOptions: SyncSettings,
        exportedLocal: BackupManga?,
        filterState: FilterState?,
    ): Boolean {
        if (localManga.version != remoteManga.version) {
            return true
        }

        // KMK -->
        // The merge can take the library state from the other side without changing the version
        if (localManga.favorite != remoteManga.favorite) {
            return true
        }
        // KMK <--

        if (syncOptions.categories) {
            val localNames = requireNotNull(filterState).categoryNames
            val remoteNames = remoteManga.categories.mapNotNull { categoriesByOrder[it]?.name }.toSet()
            if (localNames != remoteNames) return true
            // KMK --> A newer edit can keep the same visible membership.
            val remoteLinks = remoteManga.categoryLinks.associate {
                categoriesByOrder.getValue(it.order).name to (it.revision to it.removed)
            }
            if (filterState.categoryLinks != remoteLinks) return true
            // KMK <--
        }

        if (syncOptions.customInfo &&
            getCustomMangaInfo.getRevisionStrict(localManga.id) != CustomMetadataPolicy.fromBackup(remoteManga, localManga.id)
        ) {
            return true
        }

        // KMK -->
        // Use fresh batched DB evidence, not the earlier exported history.
        // The global guard rechecks the original snapshot before apply.
        if (syncOptions.history && remoteManga.history.isNotEmpty() &&
            !SyncNoOpPolicy.historyAlreadyApplied(
                filterState?.history,
                filterState?.visibleHistory(remoteManga.history) ?: remoteManga.history,
                syncOptions.chapters,
            )
        ) {
            return true
        }
        if (syncOptions.tracking && (remoteManga.tracking.isNotEmpty() || remoteManga.trackLinks.isNotEmpty())) {
            val state = requireNotNull(filterState)
            if (state.trackLinks != remoteManga.trackLinks.toSet()) return true
            if (!SyncNoOpPolicy.tracksAlreadyApplied(state.tracks, remoteManga.tracking)) return true
            if (state.trackLinks.any { edit ->
                    edit.removed && state.tracks.any { it.trackerId == edit.syncId && it.remoteId == edit.mediaId }
                }
            ) {
                return true
            }
        }
        // Do not let the no-op shortcut hide changes in other portable details.
        // Merged relationships may require orphan relinking even when payloads match.
        if (remoteManga.mergedMangaReferences.isNotEmpty() || remoteManga.flatMetadata != null) return true
        if (remoteManga.excludedScanlators.isNotEmpty() &&
            exportedLocal?.excludedScanlators?.toSet() != remoteManga.excludedScanlators.toSet()
        ) {
            return true
        }
        if ((remoteManga.favoriteModifiedAt ?: 0L) > (localManga.favoriteModifiedAt ?: 0L) ||
            (remoteManga.initialized && !localManga.initialized)
        ) {
            return true
        }
        // KMK <--

        // Only inspect chapters when no cheaper condition already requires restore.
        // MangaRestorer still validates chapter identity before writing selected chapters.
        if (!syncOptions.chapters) return false
        val localChapters = handler.await {
            chaptersQueries.getSyncChapterComparisonByMangaId(localManga.id).executeAsList()
        }
        return areChaptersDifferent(localChapters, remoteManga.chapters)
    }

    private fun areChaptersDifferent(localChapters: List<GetSyncChapterComparisonByMangaId>, remoteChapters: List<BackupChapter>): Boolean {
        // KMK -->
        val splitUrls = SyncChapterIdentityPolicy.splitUrls(localChapters.map { it.url }, remoteChapters.map { it.url })
        val localChapterMap = localChapters.associateBy {
            SyncChapterIdentityPolicy.key(it.url, it.name, it.scanlator, it.chapter_number.toFloat(), splitUrls)
        }
        val remoteChapterMap = remoteChapters.associateBy { SyncChapterIdentityPolicy.key(it, splitUrls) }
        // A shared release can have distinct publication dates. Let the full restore matcher resolve it.
        if (localChapterMap.size != localChapters.size || remoteChapterMap.size != remoteChapters.size) return true
        // KMK <--

        if (localChapterMap.size != remoteChapterMap.size) {
            return true
        }

        for ((identity, localChapter) in localChapterMap) {
            val remoteChapter = remoteChapterMap[identity]

            // If a matching remote chapter doesn't exist, or the version numbers are different, consider them different
            if (remoteChapter == null || localChapter.version != remoteChapter.version ||
                localChapter.read != remoteChapter.read ||
                localChapter.bookmark != remoteChapter.bookmark ||
                localChapter.last_page_read != remoteChapter.lastPageRead ||
                // KMK -->
                localChapter.bookmark_version != remoteChapter.bookmarkVersion ||
                localChapter.date_upload != RestoreConflictPolicy.publicationDate(localChapter.date_upload, remoteChapter.dateUpload) ||
                localChapter.name != remoteChapter.name ||
                localChapter.scanlator?.ifBlank { null } != remoteChapter.scanlator?.ifBlank { null } ||
                localChapter.chapter_number.toFloat() != remoteChapter.chapterNumber
                // KMK <--
            ) {
                return true
            }
        }

        return false
    }

    /**
     * Filters the favorite and non-favorite manga from the backup and checks
     * if the favorite manga is different from the local database.
     * @param backup the Backup object containing the backup data.
     * @return a Pair of lists, where the first list contains different favorite manga
     * and the second list contains non-favorite manga.
     */
    private suspend fun filterFavoritesAndNonFavorites(
        backup: Backup,
        syncOptions: SyncSettings,
        localMangaMap: Map<Pair<Long, String>, List<Manga>>,
        exportedLocal: Map<Pair<Long, String>, BackupManga>,
        projectedNames: Map<Long, String>,
        removedIds: Set<Long>,
    ): Pair<List<BackupManga>, List<BackupManga>> {
        val favorites = mutableListOf<BackupManga>()
        val nonFavorites = mutableListOf<BackupManga>()
        val logTag = "filterFavoritesAndNonFavorites"
        val categoriesByOrder = backup.backupCategories.associateBy { it.order }

        val elapsedTimeMillis = measureTimeMillis {
            logcat(LogPriority.DEBUG, logTag) { "Starting to filter favorites and non-favorites from backup data." }

            // KMK -->
            for (entries in backup.backupManga.chunked(400)) {
                currentCoroutineContext().ensureActive()
                val matches = entries.map { remote ->
                    SyncSnapshotPolicy.uniqueMatch(localMangaMap[remote.source to remote.url]) to remote
                }
                val candidates = matches.mapNotNull { (local, remote) ->
                    if (local != null && acceptsSyncEntry(local, remote, syncOptions.readEntries)) local to remote else null
                }
                val states = readFilterState(candidates, syncOptions, projectedNames, removedIds)
                for ((local, remote) in matches) {
                    currentCoroutineContext().ensureActive()
                    if (acceptsSyncEntry(local, remote, syncOptions.readEntries)) {
                        if (local == null || isMangaDifferent(
                                local,
                                remote,
                                categoriesByOrder,
                                syncOptions,
                                exportedLocal[remote.source to remote.url],
                                states[local.id],
                            )
                        ) {
                            favorites.add(remote)
                        }
                    } else if ((remote.favoriteModifiedAt ?: 0L) > 0L) {
                        // readEntries may describe history outside the library without a removal event.
                        nonFavorites.add(remote)
                    }
                }
            }
            // KMK <--
        }

        val minutes = elapsedTimeMillis / 60000
        val seconds = (elapsedTimeMillis % 60000) / 1000
        logcat(LogPriority.DEBUG, logTag) {
            "Filtering completed in ${minutes}m ${seconds}s. Favorites found: ${favorites.size}, " +
                "Non-favorites found: ${nonFavorites.size}"
        }

        return Pair(favorites, nonFavorites)
    }

    /**
     * Updates the non-favorite manga in the local database with their favorite status from the backup.
     * @param nonFavorites the list of non-favorite BackupManga objects from the backup.
     */
    private suspend fun updateNonFavorites(
        nonFavorites: List<BackupManga>,
        expectedManga: Map<Pair<Long, String>, List<Manga>>,
    ) {
        // Re-read inside the transaction, after the other restore stages.
        handler.await(inTransaction = true) {
            // KMK -->
            val localMangaMap = getIncomingMangaFromDB(nonFavorites).groupBy { it.source to it.url }
            // KMK <--
            nonFavorites.forEach { remote ->
                val local = SyncSnapshotPolicy.uniqueMatch(localMangaMap[remote.source to remote.url]) ?: return@forEach
                // KMK -->
                currentCoroutineContext().ensureActive()
                applyRemoteRemoval(SyncSnapshotPolicy.uniqueMatch(expectedManga[remote.source to remote.url]), local, remote)
                // KMK <--
            }
        }
    }
}

// KMK -->
/** Compare every portable chapter field in exactly the order used by MangaBackupCreator. */
internal suspend fun Database.requireChapterExports(owners: Collection<Long>, expected: Map<Long, List<BackupChapter>>) {
    for (ids in owners.chunked(32)) {
        val context = currentCoroutineContext()
        context.ensureActive()
        var previousOwner: Long? = null
        var index = 0
        val rows = chaptersQueries.getBackupChaptersByMangaIds(ids) { _, owner, url, name, scanlator, read, bookmark, page, number, order, fetch, upload, modified, version, _, memo, bookmarkVersion ->
            if (previousOwner != owner) {
                previousOwner = owner
                index = 0
            }
            if (index % 256 == 0) context.ensureActive()
            val copy = expected.getValue(owner).getOrNull(index++)
            check(
                copy != null && copy.url == url && copy.name == name && copy.scanlator == scanlator &&
                    copy.read == read && copy.bookmark == bookmark && copy.lastPageRead == page &&
                    copy.chapterNumber == number.toFloat() && copy.sourceOrder == order &&
                    copy.dateFetch == fetch && copy.dateUpload == upload && copy.lastModifiedAt == modified &&
                    copy.version == version && copy.bookmarkVersion == bookmarkVersion &&
                    copy.memo.contentEquals(if (memo.isEmpty()) JsonObjectEmptyBytes else MemoColumnAdapter.encode(memo)),
            ) { "Local chapter changed during sync; retry required" }
        }.executeAsList()
        check(rows.size == ids.sumOf { expected.getValue(it).size }) { "Local chapter removed during sync; retry required" }
    }
}
// KMK <--

/** A missing or tied timestamp is insufficient evidence to remove a local favorite. */
internal fun canApplyRemoteRemoval(localTimestamp: Long?, remoteTimestamp: Long?): Boolean =
    remoteTimestamp != null && remoteTimestamp > 0L && remoteTimestamp > (localTimestamp ?: 0L)

// KMK -->
/** Called inside the same transaction that read local, including during retry. */
internal fun tachiyomi.data.Database.applyRemoteRemoval(expected: Manga?, local: Manga, remote: BackupManga) {
    val time = remote.favoriteModifiedAt ?: return
    if (time <= 0L || remote.favorite) return
    // A repeated removal still advances the conflict clock, without exporting a history-only owner.
    if (!local.favorite) {
        val previous = local.favoriteModifiedAt ?: return
        if (previous <= 0L || previous >= time) return
    }
    check(local.source == remote.source && local.url == remote.url) { "Mismatched removal identity" }
    SyncApplyPolicy.requireUnchanged(expected, local)
    check(canApplyRemoteRemoval(local.favoriteModifiedAt, time)) {
        "Remote removal conflicts with local library state"
    }
    if (local.favorite) mangasQueries.applySyncedFavoriteRemoval(local.id)
    // The favorite trigger stamps wall time. Retain the remote event time instead.
    mangasQueries.setFavoriteModifiedAt(time, local.id)
    if (local.favorite) mangasQueries.resetIsSyncingForManga(local.id)
}
// KMK <--

// KMK -->
/** History-only entries cannot promote, demote or resurrect a library owner. */
internal fun acceptsSyncEntry(local: Manga?, remote: BackupManga, readEntries: Boolean): Boolean {
    if (remote.favorite) return true
    return readEntries && (remote.favoriteModifiedAt ?: 0L) <= 0L &&
        local?.favorite != true && (local?.favoriteModifiedAt ?: 0L) <= 0L
}
// KMK <--

// KMK -->
/**
 * Drops the parts of a remote entry that this device doesn't sync, so restoring it
 * doesn't overwrite them with the remote device's copy.
 */
internal fun BackupManga.dropPartsNotSynced(syncOptions: SyncSettings) {
    if (!syncOptions.categories) {
        categories = emptyList()
        categoryLinks = emptyList()
    }
    if (!syncOptions.chapters) chapters = emptyList()
    if (!syncOptions.tracking) {
        tracking = emptyList()
        trackLinks = emptyList()
    }
    if (!syncOptions.history) history = emptyList()
    if (!syncOptions.customInfo) {
        customTitle = null
        customArtist = null
        customAuthor = null
        customDescription = null
        customGenre = null
        customStatus = 0
        customThumbnailUrl = null
        customModifiedAt = 0
        customCleared = false
        customEmptyGenre = false
    }
}
// KMK <--
