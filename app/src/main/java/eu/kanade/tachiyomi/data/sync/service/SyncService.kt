package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncConnectionGeneration
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupPreferencePolicy
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CustomMetadataPolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat

// KMK -->
@Serializable
data class SyncData(val backup: Backup? = null)
// KMK <--

abstract class SyncService(
    val context: Context,
    val json: Json,
    val syncPreferences: SyncPreferences,
) {
    // KMK --> Per-exchange conflicts also exclude remote tombstones from local apply.
    internal val chapterConflicts = mutableMapOf<Pair<Long, String>, Int>()
    internal val favoriteConflicts = mutableSetOf<Pair<Long, String>>()
    // KMK <--
    private val exchangeGeneration = SyncConnectionGeneration.current()
    private val exchangeSettings = syncPreferences.getSyncSettings()
    private val exchangeService = syncPreferences.syncService().get()
    private val exchangeConnection = syncPreferences.connectionIdentity(exchangeService)

    protected fun requireUnchangedSyncSettings() {
        check(
            SyncConnectionGeneration.current() == exchangeGeneration &&
                syncPreferences.getSyncSettings() == exchangeSettings &&
                syncPreferences.syncService().get() == exchangeService &&
                syncPreferences.connectionIdentity(exchangeService) == exchangeConnection,
        ) {
            "Sync settings or connection changed during exchange; retry required"
        }
        requireCurrentConnection()
    }

    protected open fun requireCurrentConnection() = Unit

    protected fun validateOutgoingBackup(backup: Backup) {
        SyncSnapshotPolicy.validate(backup)
        check(
            backup.backupPreferences.all {
                BackupPreferencePolicy.allowApp(it.key, exchangeSettings.privateSettings, forSync = true)
            } && backup.backupSourcePreferences.all { source ->
                source.prefs.all { BackupPreferencePolicy.allowSource(it, exchangeSettings.privateSettings) }
            },
        ) { "Outgoing snapshot contains excluded preferences" }
    }

    abstract suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit = {}): Backup?

    /**
     * Merges the local and remote sync data into a single JSON string.
     *
     * @param localSyncData The SData containing the local sync data.
     * @param remoteSyncData The SData containing the remote sync data.
     * @return The JSON string containing the merged sync data.
     */
    protected fun mergeSyncData(localSyncData: SyncData, remoteSyncData: SyncData): SyncData {
        // KMK --> A retry may fetch a newer event which resolves the previous tie.
        favoriteConflicts.clear()
        chapterConflicts.clear()
        // KMK <--
        SyncSnapshotPolicy.validate(requireNotNull(localSyncData.backup))
        SyncSnapshotPolicy.validate(requireNotNull(remoteSyncData.backup))
        val mergedCategoriesList =
            mergeCategoriesLists(localSyncData.backup?.backupCategories, remoteSyncData.backup?.backupCategories)

        val mergedMangaList = mergeMangaLists(
            localSyncData.backup?.backupManga,
            remoteSyncData.backup?.backupManga,
            localSyncData.backup?.backupCategories ?: emptyList(),
            remoteSyncData.backup?.backupCategories ?: emptyList(),
            mergedCategoriesList,
        )

        val mergedSourcesList =
            mergeSourcesLists(localSyncData.backup?.backupSources, remoteSyncData.backup?.backupSources)
        val mergedPreferencesList = mergePreferencesLists(
            SyncMergePolicy.remapCategoryPreferences(localSyncData.backup?.backupPreferences.orEmpty(), localSyncData.backup?.backupCategories.orEmpty(), mergedCategoriesList),
            SyncMergePolicy.remapCategoryPreferences(remoteSyncData.backup?.backupPreferences.orEmpty(), remoteSyncData.backup?.backupCategories.orEmpty(), mergedCategoriesList),
        )
        val mergedSourcePreferencesList = mergeSourcePreferencesLists(
            localSyncData.backup?.backupSourcePreferences,
            remoteSyncData.backup?.backupSourcePreferences,
        )

        // SY -->
        val mergedSavedSearchesList = mergeSavedSearchesLists(
            localSyncData.backup?.backupSavedSearches,
            remoteSyncData.backup?.backupSavedSearches,
        )
        // SY <--

        // Create the merged Backup object
        val stores = (
            remoteSyncData.backup?.backupExtensionStores.orEmpty() +
                localSyncData.backup?.backupExtensionStores.orEmpty()
            ).groupBy { it.indexUrl }
        check(stores.values.all { copies -> copies.map { it.signingKey }.distinct().size == 1 }) {
            "Conflicting extension repository signing keys"
        }
        val includePrivate = exchangeSettings.privateSettings
        val mergedBackup = Backup(
            backupManga = mergedMangaList,
            backupCategories = mergedCategoriesList,
            backupSources = mergedSourcesList,
            backupPreferences = mergedPreferencesList.filter { BackupPreferencePolicy.allowApp(it.key, includePrivate, forSync = true) },
            // KMK -->
            backupSourcePreferences = mergedSourcePreferencesList.map { source ->
                source.copy(prefs = source.prefs.filter { BackupPreferencePolicy.allowSource(it, includePrivate) })
            }.filter { it.prefs.isNotEmpty() },
            // KMK <--
            backupExtensionStores = stores.values.map { it.last() },
            backupFeeds = (
                remoteSyncData.backup?.backupFeeds.orEmpty() +
                    localSyncData.backup?.backupFeeds.orEmpty()
                ).distinct(),

            // SY -->
            backupSavedSearches = mergedSavedSearchesList,
            // SY <--
        )

        SyncSnapshotPolicy.validate(mergedBackup)
        // KMK -->
        return SyncData(backup = mergedBackup)
        // KMK <--
    }

    /**
     * Merges two lists of BackupManga objects, selecting the most recent manga based on the lastModifiedAt value.
     * If lastModifiedAt is null for a manga, it treats that manga as the oldest possible for comparison purposes.
     * This function is designed to reconcile local and remote manga lists, ensuring the most up-to-date manga is retained.
     *
     * @param localMangaList The list of local BackupManga objects or null.
     * @param remoteMangaList The list of remote BackupManga objects or null.
     * @return A list of BackupManga objects, each representing the most recent version of the manga from either local or remote sources.
     */
    private fun mergeMangaLists(
        localMangaList: List<BackupManga>?,
        remoteMangaList: List<BackupManga>?,
        localCategories: List<BackupCategory>,
        remoteCategories: List<BackupCategory>,
        mergedCategories: List<BackupCategory>,
    ): List<BackupManga> {
        val logTag = "MergeMangaLists"

        val localMangaListSafe = localMangaList.orEmpty()
        val remoteMangaListSafe = remoteMangaList.orEmpty()

        logcat(LogPriority.DEBUG, logTag) {
            "Starting merge. Local list size: ${localMangaListSafe.size}, Remote list size: ${remoteMangaListSafe.size}"
        }

        fun mangaCompositeKey(manga: BackupManga): String {
            return "${manga.source}|${manga.url}"
        }

        // Create maps using composite keys
        val localMangaMap = localMangaListSafe.associateBy { mangaCompositeKey(it) }
        val remoteMangaMap = remoteMangaListSafe.associateBy { mangaCompositeKey(it) }
        check(localMangaMap.size == localMangaListSafe.size && remoteMangaMap.size == remoteMangaListSafe.size) { "Duplicate manga identity in sync snapshot" }

        val localCategoriesMapByOrder = localCategories.associateBy { it.order }
        val remoteCategoriesMapByOrder = remoteCategories.associateBy { it.order }
        // KMK -->
        val links = SyncLinkPolicy(mergedCategories)
        fun BackupManga.remoteCopy() = copyForMerge().also { links.remap(it, this, remoteCategoriesMapByOrder) }
        // KMK <--
        val mergedList = (localMangaMap.keys + remoteMangaMap.keys).map { key ->
            val local = localMangaMap[key]
            val remote = remoteMangaMap[key]
            when {
                local == null -> requireNotNull(remote).remoteCopy().apply {
                    // KMK -->
                    history = SyncMergePolicy.mergeHistory(remote.history, emptyList(), remote.chapters, mergedChapters = remote.chapters)
                    // KMK <--
                }
                remote == null -> local.copyForMerge().apply {
                    // KMK -->
                    if (exchangeSettings.categories) {
                        links.remap(this, local, localCategoriesMapByOrder)
                    } else {
                        categories = emptyList()
                        categoryLinks = emptyList()
                    }
                    if (!exchangeSettings.tracking) {
                        tracking = emptyList()
                        trackLinks = emptyList()
                    }
                    history = SyncMergePolicy.mergeHistory(local.history, emptyList(), local.chapters, mergedChapters = local.chapters)
                    // KMK <--
                }
                else -> {
                    val winner = if (local.version >= remote.version) local else remote
                    val localTime = local.favoriteModifiedAt ?: 0L
                    val remoteTime = remote.favoriteModifiedAt ?: 0L
                    // KMK --> Neither side may undo an equally recent library action.
                    // Keep the entire cloud row intact and withhold it from local restore.
                    if (localTime > 0L && localTime == remoteTime && local.favorite != remote.favorite) {
                        favoriteConflicts.add(remote.source to remote.url)
                        return@map remote.remoteCopy()
                    }
                    // KMK <--
                    val favoriteWinner = when {
                        localTime > remoteTime -> local
                        remoteTime > localTime -> remote
                        local.favorite != remote.favorite -> if (local.favorite) local else remote
                        else -> winner
                    }
                    winner.copyForMerge().apply {
                        CustomMetadataPolicy.copyPreferred(this, local, remote, exchangeSettings.customInfo)
                        // KMK -->
                        val splitUrls = SyncChapterIdentityPolicy.splitUrlsForMerge(local.chapters, remote.chapters, local.history, remote.history)
                        try {
                            chapters = SyncMergePolicy.mergeChapters(local.chapters, remote.chapters, splitUrls)
                        } catch (e: SyncSnapshotPolicy.InvalidSnapshot) {
                            if (e.reason != "duplicate_chapter") throw e
                            chapterConflicts[remote.source to remote.url] = e.counts.getValue("duplicate_chapter_rows")
                            return@map remote.remoteCopy()
                        }
                        history = SyncMergePolicy.mergeHistory(local.history, remote.history, local.chapters, remote.chapters, chapters, splitUrls)
                        // KMK <--
                        favorite = favoriteWinner.favorite
                        favoriteModifiedAt = favoriteWinner.favoriteModifiedAt
                        dateAdded = favoriteWinner.dateAdded
                        // KMK -->
                        if (exchangeSettings.tracking) {
                            links.mergeTracks(this, winner, if (winner === local) remote else local)
                        } else {
                            tracking = remote.tracking
                            trackLinks = remote.trackLinks
                        }
                        if (exchangeSettings.categories) {
                            links.mergeCategories(
                                this,
                                local,
                                remote,
                                localCategoriesMapByOrder,
                                remoteCategoriesMapByOrder,
                                legacyWinner = favoriteWinner.takeUnless { local.version == remote.version && localTime == remoteTime },
                            )
                        } else {
                            links.remap(this, remote, remoteCategoriesMapByOrder)
                        }
                        // KMK <--
                    }
                }
            }
        }

        logcat(LogPriority.DEBUG, logTag) {
            val favorites = mergedList.count { it.favorite }
            "Merge completed. Total merged manga: ${mergedList.size}, Favorites: $favorites, " +
                "Non-Favorites: ${mergedList.size - favorites}"
        }

        return mergedList
    }

    /**
     * Merges two lists of SyncCategory objects, prioritizing the category with the most recent order value.
     *
     * @param localCategoriesList The list of local SyncCategory objects.
     * @param remoteCategoriesList The list of remote SyncCategory objects.
     * @return The merged list of SyncCategory objects.
     */
    private fun mergeCategoriesLists(
        localCategoriesList: List<BackupCategory>?,
        remoteCategoriesList: List<BackupCategory>?,
    ): List<BackupCategory> {
        return SyncMergePolicy.mergeCategories(localCategoriesList.orEmpty(), remoteCategoriesList.orEmpty())
    }

    private fun mergeSourcesLists(
        localSources: List<BackupSource>?,
        remoteSources: List<BackupSource>?,
    ): List<BackupSource> {
        return (remoteSources.orEmpty() + localSources.orEmpty()).distinctBy { it.sourceId }
    }

    private fun mergePreferencesLists(
        localPreferences: List<BackupPreference>?,
        remotePreferences: List<BackupPreference>?,
    ): List<BackupPreference> {
        return SyncMergePolicy.mergePreferences(localPreferences.orEmpty(), remotePreferences.orEmpty())
    }

    private fun mergeSourcePreferencesLists(
        localPreferences: List<BackupSourcePreferences>?,
        remotePreferences: List<BackupSourcePreferences>?,
    ): List<BackupSourcePreferences> {
        val local = localPreferences.orEmpty().groupBy { it.sourceKey }
        val remote = remotePreferences.orEmpty().groupBy { it.sourceKey }
        return (local.keys + remote.keys).map { key ->
            BackupSourcePreferences(
                key,
                SyncMergePolicy.mergePreferences(
                    local[key].orEmpty().flatMap { it.prefs },
                    remote[key].orEmpty().flatMap { it.prefs },
                ),
            )
        }
    }

    // SY -->
    private fun mergeSavedSearchesLists(
        localSearches: List<BackupSavedSearch>?,
        remoteSearches: List<BackupSavedSearch>?,
    ): List<BackupSavedSearch> {
        return (localSearches.orEmpty() + remoteSearches.orEmpty()).distinct()
    }
}

/** Copy the mutable entry container; nested records are read-only during merge. */
private fun BackupManga.copyForMerge() = BackupManga(
    source = source,
    url = url,
    title = title,
    artist = artist,
    author = author,
    description = description,
    genre = genre,
    status = status,
    thumbnailUrl = thumbnailUrl,
    dateAdded = dateAdded,
    viewer = viewer,
    chapters = chapters,
    categories = categories,
    tracking = tracking,
    favorite = favorite,
    chapterFlags = chapterFlags,
    viewer_flags = viewer_flags,
    history = history,
    updateStrategy = updateStrategy,
    lastModifiedAt = lastModifiedAt,
    favoriteModifiedAt = favoriteModifiedAt,
    excludedScanlators = excludedScanlators,
    version = version,
    notes = notes,
    initialized = initialized,
    memo = memo,
    mergedMangaReferences = mergedMangaReferences,
    flatMetadata = flatMetadata,
    customStatus = customStatus,
    customThumbnailUrl = customThumbnailUrl,
    customTitle = customTitle,
    customArtist = customArtist,
    customAuthor = customAuthor,
    customDescription = customDescription,
    customGenre = customGenre,
    // KMK -->
    customModifiedAt = customModifiedAt,
    customCleared = customCleared,
    customEmptyGenre = customEmptyGenre,
    categoryLinks = categoryLinks,
    trackLinks = trackLinks,
    // KMK <--
)
