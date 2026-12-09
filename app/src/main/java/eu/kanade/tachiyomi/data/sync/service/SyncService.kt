package eu.kanade.tachiyomi.data.sync.service

import android.content.Context
import eu.kanade.domain.sync.SyncConnectionGeneration
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupPreferencePolicy
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.restore.restorers.CustomMetadataPolicy
import eu.kanade.tachiyomi.data.backup.restore.restorers.TrackerRestorePolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import logcat.LogPriority
import logcat.logcat

@Serializable
data class SyncData(
    val deviceId: String = "",
    val backup: Backup? = null,
)

abstract class SyncService(
    val context: Context,
    val json: Json,
    val syncPreferences: SyncPreferences,
) {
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
                source.prefs.all { BackupPreferencePolicy.allowSource(it.key, exchangeSettings.privateSettings) }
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
            backupSourcePreferences = mergedSourcePreferencesList.map { source ->
                source.copy(prefs = source.prefs.filter { BackupPreferencePolicy.allowSource(it.key, includePrivate) })
            }.filter { it.prefs.isNotEmpty() },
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
        // Create the merged SData object
        return SyncData(
            deviceId = syncPreferences.uniqueDeviceID(),
            backup = mergedBackup,
        )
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
        val mergedCategoriesMapByName = mergedCategories.associateBy { it.name }

        fun remapCategories(manga: BackupManga, original: Map<Long, BackupCategory>): List<Long> =
            SyncMergePolicy.remapCategoryOrders(manga.categories, original, mergedCategoriesMapByName)

        val syncCategories = exchangeSettings.categories
        val mergedList = (localMangaMap.keys + remoteMangaMap.keys).map { key ->
            val local = localMangaMap[key]
            val remote = remoteMangaMap[key]
            when {
                local == null -> requireNotNull(remote).copyForMerge().apply {
                    categories = remapCategories(remote, remoteCategoriesMapByOrder)
                }
                remote == null -> local.copyForMerge().apply {
                    categories = remapCategories(local, localCategoriesMapByOrder)
                }
                else -> {
                    val winner = if (local.version >= remote.version) local else remote
                    val localTime = local.favoriteModifiedAt ?: 0L
                    val remoteTime = remote.favoriteModifiedAt ?: 0L
                    val favoriteWinner = when {
                        localTime > remoteTime -> local
                        remoteTime > localTime -> remote
                        local.favorite != remote.favorite -> if (local.favorite) local else remote
                        else -> winner
                    }
                    winner.copyForMerge().apply {
                        CustomMetadataPolicy.copyPreferred(this, local, remote, exchangeSettings.customInfo)
                        chapters = mergeChapters(local.chapters, remote.chapters)
                        history = SyncMergePolicy.mergeHistory(local.history, remote.history)
                        // A tracker service ID alone does not identify the tracked media.
                        val other = if (winner === local) remote else local
                        tracking = TrackerRestorePolicy.mergeSnapshots(winner.tracking, other.tracking)
                        favorite = favoriteWinner.favorite
                        favoriteModifiedAt = favoriteWinner.favoriteModifiedAt
                        dateAdded = favoriteWinner.dateAdded
                        categories = when {
                            !syncCategories -> remapCategories(remote, remoteCategoriesMapByOrder)
                            local.version == remote.version && localTime == remoteTime ->
                                (
                                    remapCategories(local, localCategoriesMapByOrder) +
                                        remapCategories(remote, remoteCategoriesMapByOrder)
                                    ).distinct()
                            favoriteWinner === local -> remapCategories(local, localCategoriesMapByOrder)
                            else -> remapCategories(remote, remoteCategoriesMapByOrder)
                        }
                    }
                }
            }
        }

        // Counting favorites and non-favorites
        val (favorites, nonFavorites) = mergedList.partition { it.favorite }

        logcat(LogPriority.DEBUG, logTag) {
            "Merge completed. Total merged manga: ${mergedList.size}, Favorites: ${favorites.size}, " +
                "Non-Favorites: ${nonFavorites.size}"
        }

        return mergedList
    }

/**
     * Merges two lists of BackupChapter objects, selecting the most recent chapter based on the lastModifiedAt value.
     * If lastModifiedAt is null for a chapter, it treats that chapter as the oldest possible for comparison purposes.
     * This function is designed to reconcile local and remote chapter lists, ensuring the most up-to-date chapter is retained.
     *
     * @param localChapters The list of local BackupChapter objects.
     * @param remoteChapters The list of remote BackupChapter objects.
     * @return A list of BackupChapter objects, each representing the most recent version of the chapter from either local or remote sources.
     *
     * - This function is used in scenarios where local and remote chapter lists need to be synchronized.
     * - It iterates over the union of the URLs from both local and remote chapters.
     * - For each URL, it compares the corresponding local and remote chapters based on the lastModifiedAt value.
     * - If only one source (local or remote) has the chapter for a URL, that chapter is used.
     * - If both sources have the chapter, the one with the more recent lastModifiedAt value is chosen.
     * - If lastModifiedAt is null or missing, the chapter is considered the oldest for safety, ensuring that any chapter with a valid timestamp is preferred.
     * - The resulting list contains the most recent chapters from the combined set of local and remote chapters.
     */
    private fun mergeChapters(
        localChapters: List<BackupChapter>,
        remoteChapters: List<BackupChapter>,
    ): List<BackupChapter> {
        val logTag = "MergeChapters"

        fun chapterCompositeKey(chapter: BackupChapter): String {
            return chapter.url
        }

        val localChapterMap = localChapters.associateBy { chapterCompositeKey(it) }
        val remoteChapterMap = remoteChapters.associateBy { chapterCompositeKey(it) }
        check(localChapterMap.size == localChapters.size && remoteChapterMap.size == remoteChapters.size) { "Duplicate chapter identity in sync snapshot" }

        logcat(LogPriority.DEBUG, logTag) {
            "Starting chapter merge. Local chapters: ${localChapters.size}, Remote chapters: ${remoteChapters.size}"
        }

        // Merge both chapter maps based on version numbers
        val mergedChapters = (localChapterMap.keys + remoteChapterMap.keys).distinct().mapNotNull { compositeKey ->
            val localChapter = localChapterMap[compositeKey]
            val remoteChapter = remoteChapterMap[compositeKey]

            when {
                localChapter != null && remoteChapter != null ->
                    SyncMergePolicy.mergeChapter(localChapter, remoteChapter, localChapters.size < remoteChapters.size)
                localChapter != null -> localChapter
                else -> remoteChapter
            }
        }

        logcat(LogPriority.DEBUG, logTag) { "Chapter merge completed. Total merged chapters: ${mergedChapters.size}" }

        return mergedChapters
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
)
