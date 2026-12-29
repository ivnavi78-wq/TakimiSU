package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BackupPreferencePolicy
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ExtensionStoreRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.FeedRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.createFileInCacheDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class BackupRestorer(
    private val context: Context,
    private val notifier: BackupNotifier,
    private val isSync: Boolean,

    private val categoriesRestorer: CategoriesRestorer = CategoriesRestorer(),
    private val preferenceRestorer: PreferenceRestorer = PreferenceRestorer(context),
    private val extensionStoreRestorer: ExtensionStoreRestorer = ExtensionStoreRestorer(),
    private val mangaRestorer: MangaRestorer = MangaRestorer(isSync),
    // SY -->
    // KMK -->
    private val feedRestorer: FeedRestorer = FeedRestorer(),
    // KMK <--
    // SY <--
    // KMK -->
    private val progressNotificationId: Int = Notifications.ID_RESTORE_PROGRESS,
    private val beforeCategoryApply: suspend () -> Unit = {},
    // KMK <--
) {

    private var restoreAmount = 0
    private var restoreProgress = 0
    private val errors = mutableListOf<Pair<Date, String>>()
    internal var stage = "decode"
        private set
    private var attemptedFavorites = 0
    private var restoredFavorites = 0
    private val failuresByReason = mutableMapOf<String, Int>()
    // KMK -->
    internal var syncDeferredHistoryRows = 0
        private set
    // KMK <--

    // KMK -->
    internal var omittedFrozen = 0
        private set

    private fun recordError(code: String, description: String, count: Int = 1) {
        failuresByReason[code] = (failuresByReason[code] ?: 0) + count
        errors.add(Date() to description)
    }
    // KMK <--

    internal fun diagnosticCounts(): Map<String, Int> = buildMap {
        put("favorites_attempted", attemptedFavorites)
        put("favorites_restored", restoredFavorites)
        put("errors_total", errors.size)
        // KMK -->
        if (omittedFrozen > 0) put("backup_frozen_omitted", omittedFrozen)
        // KMK <--
        putAll(failuresByReason)
    }

    suspend fun restore(uri: Uri, options: RestoreOptions): Int {
        val startTime = SystemClock.elapsedRealtime()
        val caller = currentCoroutineContext()
        val backup = BackupDecoder(context).decode(uri) { caller.ensureActive() }
        return restore(backup, options, startTime)
    }

    /** Apply a decoded sync snapshot directly, returning the number of reported failures. */
    internal suspend fun restore(
        backup: Backup,
        options: RestoreOptions,
        startTime: Long = SystemClock.elapsedRealtime(),
        notifyCompletion: Boolean = true,
        // KMK -->
        checkpoint: RestoreCheckpoint? = null,
        // KMK <--
    ): Int {
        stage = "preflight"
        RestoreMutationGate.requireNoPendingMigration()
        attemptedFavorites = 0
        restoredFavorites = 0
        // KMK -->
        syncDeferredHistoryRows = 0
        omittedFrozen = 0
        // KMK <--
        failuresByReason.clear()
        restoreAmount = 0
        restoreProgress = 0
        errors.clear()
        currentCoroutineContext().ensureActive()
        val caller = currentCoroutineContext()
        // KMK -->
        if (options.categories) {
            BackupCategorySnapshotPolicy.validateIdentities(backup.backupCategories, backup.categoryRemovals)
        }
        // KMK <--
        if (options.libraryEntries) {
            ReadingSessionRestorePolicy.validateSnapshot(backup.backupManga) { caller.ensureActive() }
            // KMK --> Validate selected link revisions before the first section can commit.
            for (manga in backup.backupManga) {
                caller.ensureActive()
                check(BackupLinkPolicy.validTracks(manga)) { "Invalid tracker link revision" }
                if (options.categories && backup.backupCategories.isEmpty()) {
                    check(manga.categoryLinks.isEmpty()) { "Missing category definitions for link revisions" }
                }
            }
            // KMK <--
        }
        if (options.categories && options.libraryEntries && backup.backupCategories.isNotEmpty()) {
            // Reject unresolved selected category links before any restore mutation.
            BackupCategorySnapshotPolicy.validateLinks(backup.backupCategories, backup.backupManga) { caller.ensureActive() }
        }
        stage = "portable_decode"
        val snapshot = if (options.appSettings && !isSync) {
            try {
                portablePayload(backup.backupPreferences)?.let(TakimiBackupManager::decodePortableSnapshot)?.forRestore(options)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Optional Takimi metadata must not prevent restoration of native library entries.
                recordError("portable_decode", "Portable metadata decode: ${crashCategory(e)}")
                null
            }
        } else {
            null
        }

        if (options.appSettings && !isSync && snapshot == null &&
            backup.backupPreferences.forRestore(options).any { BackupPreferencePolicy.isLocalIdentityKey(it.key) }
        ) {
            recordError("legacy_local_metadata", "TakimiSU: legacy local-ID metadata cannot be safely restored without a portable snapshot")
        }

        val portablePreferenceKeys = snapshot?.prefs?.let {
            it.booleans.keys + it.ints.keys + it.floats.keys + it.strings.keys + it.stringSets.keys
        }.orEmpty().filter(TakimiBackupManager::isRegisteredPortablePreference).toSet()
        currentCoroutineContext().ensureActive()
        restoreFromBackup(backup, options, portablePreferenceKeys, checkpoint)
        if (snapshot != null) {
            omittedFrozen = snapshot.unconfirmedFrozenCount
            // KMK -->
            section(checkpoint, "portable_apply") {
                try {
                    // KMK --> The archive never contained the omitted records. Report them even if another operation fails.
                    val portable = if (options.categories && backup.backupCategories.any { it.syncKey.isNotEmpty() }) {
                        snapshot.remapCategories(categoriesRestorer.targets(backup.backupCategories).portableNames())
                    } else {
                        snapshot
                    }
                    val result = TakimiBackupManager.restorePortableSnapshot(portable, Injekt.get<GetFavorites>().await())
                    for ((code, count) in result.restoreFailures) {
                        recordError(code, "Portable metadata: $code ($count)", count)
                    }
                    // KMK <--
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    recordError("portable_apply", "Portable metadata: ${crashCategory(e)}")
                }
            }
            // KMK <--
        }
        if (options.appSettings) {
            // KMK -->
            section(checkpoint, "schedule") {
                try {
                    preferenceRestorer.rescheduleTasks()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    recordError("library_schedule", "Library schedule: ${crashCategory(e)}")
                }
            }
            // KMK <--
        }

        currentCoroutineContext().ensureActive()
        val time = (SystemClock.elapsedRealtime() - startTime).coerceAtLeast(0L)
        // KMK --> Do not resurrect an already dismissed notification on replay.
        section(checkpoint, "completion") {
            val logFile = writeErrorLog()
            if (notifyCompletion || errors.isNotEmpty()) {
                notifier.showRestoreComplete(time, errors.size, logFile.parent, logFile.name, isSync, progressNotificationId, omittedFrozen)
            }
        }
        // KMK <--
        return errors.size
    }

    // KMK -->
    private suspend inline fun section(checkpoint: RestoreCheckpoint?, name: String, steps: Int = 0, block: () -> Unit) {
        currentCoroutineContext().ensureActive()
        stage = name
        if (checkpoint?.skip(name) == true) {
            restoreProgress += steps
            return
        }
        val before = errors.size
        block()
        // Independent successful settings must survive a failed library entry or malformed legacy metadata.
        // Portable mappings and the schedule depend on earlier writes, so retry those after partial restoration.
        val independent = name != "portable_apply" && name != "schedule" && name != "completion"
        checkpoint?.recordResult(name, errors.isEmpty() || (independent && errors.size == before))
    }

    private suspend fun restoreFromBackup(
        backup: Backup,
        options: RestoreOptions,
        portablePreferenceKeys: Set<String>,
        checkpoint: RestoreCheckpoint?,
    ) {
        // KMK <--
        if (options.libraryEntries) {
            restoreAmount += backup.backupManga.size
        }
        if (options.categories) {
            restoreAmount += 1
        }
        // SY -->
        if (options.savedSearchesFeeds) {
            restoreAmount += 1
        }
        // SY <--
        if (options.appSettings) {
            restoreAmount += 1
        }
        if (options.extensionStores) {
            restoreAmount += backup.backupExtensionStores.size
        }
        if (options.sourceSettings) {
            restoreAmount += 1
        }

        // KMK -->
        if (checkpoint != null && checkpoint.hasLibrary) {
            attemptedFavorites = backup.backupManga.count { it.favorite }
            restoredFavorites = attemptedFavorites
        }
        // KMK <--
        coroutineScope {
            if (options.categories) {
                // KMK -->
                section(checkpoint, "categories", 1) {
                    restoreCategories(backup)
                }
                // KMK <--
            }
            if (options.libraryEntries && !isSync) {
                // Restore the core library before independent settings and feeds.
                // KMK -->
                section(checkpoint, "library", backup.backupManga.size) {
                    restoreManga(backup.backupManga, if (options.categories) backup.backupCategories else emptyList())
                }
                // KMK <--
            }
            // SY -->
            if (options.savedSearchesFeeds) {
                // KMK -->
                section(checkpoint, "feeds", 1) {
                    restoreSavedSearches(
                        backup.backupSavedSearches,
                        // KMK -->
                        backup.backupFeeds,
                        // KMK <--
                    )
                }
                // KMK <--
            }
            // SY <--
            if (options.appSettings) {
                // KMK -->
                section(checkpoint, "app_settings", 1) {
                    restoreAppPreferences(
                        backup.backupPreferences.forRestore(options).filter {
                            it.key != TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY &&
                                !BackupPreferencePolicy.isLocalIdentityKey(it.key) &&
                                it.key !in portablePreferenceKeys &&
                                BackupPreferencePolicy.allowApp(it.key, includePrivate = true, forSync = isSync)
                        },
                        backup.backupCategories.takeIf { options.categories },
                    )
                }
                // KMK <--
            }
            if (options.sourceSettings) {
                // KMK -->
                section(checkpoint, "source_settings", 1) {
                    restoreSourcePreferences(
                        backup.backupSourcePreferences.map { source ->
                            source.copy(prefs = source.prefs.filter { BackupPreferencePolicy.allowSource(it.key, includePrivate = true) })
                        },
                    )
                }
                // KMK <--
            }
            if (options.libraryEntries && isSync) {
                // KMK -->
                section(checkpoint, "library", backup.backupManga.size) {
                    restoreManga(backup.backupManga, if (options.categories) backup.backupCategories else emptyList())
                }
                // KMK <--
            }
            if (options.extensionStores) {
                // KMK -->
                section(checkpoint, "extension_stores", backup.backupExtensionStores.size) {
                    restoreExtensionStores(backup.backupExtensionStores)
                }
                // KMK <--
            }

            // TODO: optionally trigger online library + tracker update
        }
    }

    // KMK -->
    context(scope: CoroutineScope)
    private suspend fun restoreCategories(backup: Backup) {
        scope.ensureActive()
        categoriesRestorer(
            backup.backupCategories,
            isSync = isSync,
            removals = if (isSync) backup.categoryRemovals else emptyList(),
            beforeApply = beforeCategoryApply,
        )
        // KMK <--

        restoreProgress += 1
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.categories),
                restoreProgress,
                restoreAmount,
                isSync,
                progressNotificationId,
            )
                // KMK -->
                .show(progressNotificationId)
            // KMK <--
        }
    }

    // SY -->
    private suspend fun CoroutineScope.restoreSavedSearches(
        backupSavedSearches: List<BackupSavedSearch>,
        // KMK -->
        backupFeeds: List<BackupFeed>,
        // KMK <--
    ) {
        ensureActive()
        // KMK -->
        feedRestorer.restoreFeeds(backupFeeds, backupSavedSearches)
        // KMK <--

        restoreProgress += 1
        with(notifier) {
            showRestoreProgress(
                context.stringResource(KMR.strings.saved_searches_feeds),
                restoreProgress,
                restoreAmount,
                isSync,
                progressNotificationId,
            )
                // KMK -->
                .show(progressNotificationId)
            // KMK <--
        }
    }
    // SY <--

    private suspend fun CoroutineScope.restoreManga(
        backupMangas: List<BackupManga>,
        backupCategories: List<BackupCategory>,
    ) {
        // KMK --> One lookup per batch. Deleted category IDs are reserved and cannot be reassigned.
        val targets = categoriesRestorer.targets(backupCategories)
        // KMK <--
        mangaRestorer.sortByNew(backupMangas)
            .forEach {
                ensureActive()

                if (it.favorite) attemptedFavorites++
                try {
                    // KMK -->
                    mangaRestorer.restore(it, targets)
                    // Count only committed entries; a failed manga transaction is reported as an error.
                    syncDeferredHistoryRows += mangaRestorer.syncDeferredHistoryRows
                    // KMK <--
                    if (it.favorite) restoredFavorites++
                    for ((reason, conflicts) in listOf(
                        "library_chapter_identity_conflict" to mangaRestorer.manualChapterConflicts,
                        "library_history_identity_conflict" to mangaRestorer.manualHistoryConflicts,
                        // KMK -->
                        "library_history_chapter_missing" to mangaRestorer.missingHistoryChapters,
                        // KMK <--
                    )) {
                        if (conflicts > 0) {
                            recordError(reason, "Library entry: $reason ($conflicts)", conflicts)
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val reason = "library_${mangaRestorer.restoreStage}_${crashCategory(e)}"
                    recordError(reason, "Library entry: $reason")
                }

                restoreProgress += 1
                with(notifier) {
                    showRestoreProgress(it.title, restoreProgress, restoreAmount, isSync, progressNotificationId)
                        // KMK -->
                        .show(progressNotificationId)
                    // KMK <--
                }
            }
    }

    private suspend fun CoroutineScope.restoreAppPreferences(
        preferences: List<BackupPreference>,
        categories: List<BackupCategory>?,
    ) {
        ensureActive()
        val failureCount = preferenceRestorer.restoreApp(preferences, categories)
        repeat(failureCount) { recordError("app_preference", "App preference: failed") }

        restoreProgress += 1
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.app_settings),
                restoreProgress,
                restoreAmount,
                isSync,
                progressNotificationId,
            )
                // KMK -->
                .show(progressNotificationId)
            // KMK <--
        }
    }

    private suspend fun CoroutineScope.restoreSourcePreferences(preferences: List<BackupSourcePreferences>) {
        ensureActive()
        val failureCount = preferenceRestorer.restoreSource(preferences)
        repeat(failureCount) { recordError("source_preference", "Source preference: failed") }

        restoreProgress += 1
        with(notifier) {
            showRestoreProgress(
                context.stringResource(MR.strings.source_settings),
                restoreProgress,
                restoreAmount,
                isSync,
                progressNotificationId,
            )
                // KMK -->
                .show(progressNotificationId)
            // KMK <--
        }
    }

    private suspend fun CoroutineScope.restoreExtensionStores(
        backupExtensionStores: List<BackupExtensionStore>,
    ) {
        backupExtensionStores
            .forEach {
                ensureActive()

                try {
                    extensionStoreRestorer(it)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    recordError("extension_store", "Extension store: ${crashCategory(e)}")
                }

                restoreProgress += 1
                // KMK -->
                with(notifier) {
                    // KMK <--
                    showRestoreProgress(
                        context.stringResource(MR.strings.extensionStores),
                        restoreProgress,
                        restoreAmount,
                        isSync,
                        progressNotificationId,
                    )
                        // KMK -->
                        .show(progressNotificationId)
                    // KMK <--
                }
            }
    }

    private fun writeErrorLog(): File {
        try {
            if (errors.isNotEmpty()) {
                val file = context.createFileInCacheDir("komikku_restore_error.txt")
                val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

                file.bufferedWriter().use { out ->
                    errors.forEach { (date, message) ->
                        out.write("[${sdf.format(date)}] $message\n")
                    }
                }
                return file
            }
        } catch (_: Exception) {
            // Empty
        }
        return File("")
    }
}

/** Legacy native backups store one optional string payload under this reserved key. */
internal fun portablePayload(preferences: List<BackupPreference>): String? {
    val entries = preferences.filter { it.key == TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY }
    check(entries.size <= 1) { "Duplicate portable metadata" }
    val entry = entries.singleOrNull() ?: return null
    val raw = (entry.value as? StringPreferenceValue)?.value ?: error("Invalid portable metadata type")
    return raw.takeIf(String::isNotBlank)
}
