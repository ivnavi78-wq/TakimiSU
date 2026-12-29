package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.LocalHistoryResetPolicy
import eu.kanade.tachiyomi.data.backup.historyResetTimes
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupFlatMetadata
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import exh.EXHMigrations
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.UpdateStrategyColumnAdapter
import tachiyomi.data.manga.MangaMapper
import tachiyomi.data.manga.MergedMangaMapper
import tachiyomi.data.track.insertTrackRow
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.InsertFlatMetadata
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.time.ZonedDateTime
import java.util.Date

class MangaRestorer(
    private var isSync: Boolean = false,

    private val handler: DatabaseHandler = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getMangaByUrlAndSourceId: GetMangaByUrlAndSourceId = Injekt.get(),
    private val getChaptersByMangaId: GetChaptersByMangaId = Injekt.get(),
    private val updateManga: UpdateManga = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    fetchInterval: FetchInterval = Injekt.get(),
    // SY -->
    private val setCustomMangaInfo: SetCustomMangaInfo = Injekt.get(),
    private val insertFlatMetadata: InsertFlatMetadata = Injekt.get(),
    // SY <--
    private val beforeRestore: suspend (BackupManga, Manga?) -> Unit = { _, _ -> },
    private val expectedCustomInfo: ((Long) -> CustomMangaInfo?)? = null,
) {
    internal var restoreStage = "identity"
        private set
    internal var manualChapterConflicts = 0
        private set
    // KMK -->
    internal var missingHistoryChapters = 0
        private set
    // KMK <--
    internal var manualHistoryConflicts = 0
        private set
    private val manualIncomingIdentities = mutableMapOf<String, List<BackupHistoryChapterIdentity>>()
    private val manualAmbiguousHistoryUrls = mutableSetOf<String>()
    // KMK -->
    internal var syncDeferredHistoryRows = 0
        private set
    private var syncedChapterTargets = emptyMap<String, List<SyncChapterRestorePolicy.RestoredChapter>>()
    // KMK <--
    private var now = ZonedDateTime.now()
    private var currentFetchWindow = fetchInterval.getWindow(now)

    init {
        now = ZonedDateTime.now()
        currentFetchWindow = fetchInterval.getWindow(now)
    }

    suspend fun sortByNew(backupMangas: List<BackupManga>): List<BackupManga> {
        // KMK -->
        if (backupMangas.isEmpty()) return emptyList()
        // Exact incoming identities also avoid scanning unrelated catalog entries.
        val urlsBySource = handler.await(inTransaction = true) {
            backupMangas.groupBy { it.source }.mapValues { (source, entries) ->
                buildSet {
                    for (urls in entries.map { it.url }.distinct().chunked(400)) {
                        currentCoroutineContext().ensureActive()
                        addAll(mangasQueries.getSyncExistingUrlsBySource(source, urls).executeAsList())
                    }
                }
            }
        }
        // KMK <--

        return backupMangas
            .sortedWith(
                // KMK -->
                compareBy<BackupManga> { it.source == MERGED_SOURCE_ID }
                    // KMK <--
                    .then(compareBy { it.url in urlsBySource[it.source].orEmpty() })
                    .then(compareByDescending { it.lastModifiedAt }),
            )
    }

    /**
     * Restore a single manga
     */
    suspend fun restore(
        backupManga: BackupManga,
        backupCategories: List<BackupCategory>,
        // KMK -->
    ) = restore(backupManga, loadCategoryTargets(backupCategories, getCategories, handler))

    internal suspend fun restore(
        backupManga: BackupManga,
        backupCategories: CategoryTargets,
    ) {
        // KMK <--
        restoreStage = "identity"
        manualChapterConflicts = 0
        manualHistoryConflicts = 0
        // KMK -->
        missingHistoryChapters = 0
        // KMK <--
        manualIncomingIdentities.clear()
        manualAmbiguousHistoryUrls.clear()
        // KMK -->
        syncDeferredHistoryRows = 0
        syncedChapterTargets = emptyMap()
        // KMK <--
        handler.await(inTransaction = true) {
            val manga = EXHMigrations.migrateBackupEntry(backupManga.getMangaImpl())
            check(mangasQueries.countMangaByUrlAndSource(manga.url, manga.source).executeAsOne() <= 1L) {
                "Ambiguous local manga identity"
            }
            val dbManga = getMangaByUrlAndSourceId.await(manga.url, manga.source)
            // KMK --> Observe cancellation at the transaction boundary on native and sync restores.
            currentCoroutineContext().ensureActive()
            beforeRestore(backupManga, dbManga)
            // KMK <--
            if (isSync && dbManga != null) {
                check(
                    !RestoreConflictPolicy.conflictsWithLocalRemoval(
                        dbManga.favorite,
                        dbManga.favoriteModifiedAt,
                        manga.favorite,
                        manga.favoriteModifiedAt,
                    ),
                ) { "Incoming favorite conflicts with local removal" }
            }
            // KMK --> Capture the local revision before applying any section. A changed edit aborts the title.
            val hasCustom = backupManga.customCleared || CustomMetadataPolicy.fromBackup(backupManga, 0L) != null
            val previous = when {
                !hasCustom || dbManga == null -> null
                isSync -> checkNotNull(expectedCustomInfo) { "Missing sync custom metadata guard" }(dbManga.id)
                else -> setCustomMangaInfo.getRevisionStrict(dbManga.id)
            }
            // KMK <--
            restoreStage = "manga_row"
            val restoredManga = if (dbManga == null) {
                restoreNewManga(manga)
            } else {
                restoreExistingManga(manga, dbManga)
            }

            // KMK -->
            // Applying the synced library state fires the favorite trigger, which stamps this device's time on it.
            // Keep the synced time, so the next sync doesn't take this copy as the latest library change.
            if (isSync) {
                RestoreConflictPolicy.favoriteTimestamp(dbManga?.favoriteModifiedAt, manga.favoriteModifiedAt)
                    ?.let { mangasQueries.setFavoriteModifiedAt(it, restoredManga.id) }
            }
            // KMK <--

            // KMK --> Keep section data together with its independent link revisions.
            restoreMangaDetails(restoredManga, backupManga, backupCategories)
            // KMK <--

            // Both manual restore and sync write with is_syncing = 1.
            // Clear the flag before committing the manga transaction, otherwise future
            // user edits may never increment its version.
            restoreStage = "commit"
            mangasQueries.resetIsSyncingForManga(restoredManga.id)
            chaptersQueries.resetIsSyncingForManga(restoredManga.id)
            // KMK --> Keep the file write last and undo it if the outer SQL transaction rolls back.
            if (hasCustom) {
                restoreStage = "custom_metadata"
                val incoming = checkNotNull(CustomMetadataPolicy.fromBackup(backupManga, restoredManga.id))
                val chosen = checkNotNull(CustomMetadataPolicy.preferred(previous, incoming, manual = !isSync))
                if (previous != chosen) {
                    val before = editReceiptQueries.readReceipt().executeAsOne()
                    val after = java.util.UUID.randomUUID().toString()
                    transaction {
                        editReceiptQueries.advance(replacement = after, expected = before)
                        check(editReceiptQueries.readReceipt().executeAsOne() == after)
                        afterRollback { setCustomMangaInfo.finishRestore(after, committed = false) }
                        afterCommit {
                            setCustomMangaInfo.finishRestore(after, committed = true)
                            // SQLDelight may have notified observers before the hook published the edit.
                            Injekt.get<app.cash.sqldelight.db.SqlDriver>().notifyListeners("mangas")
                        }
                        check(setCustomMangaInfo.beginRestore(previous, chosen, before, after)) {
                            "Custom metadata changed during restore"
                        }
                    }
                }
                restoreStage = "commit"
            }
            // KMK <--
        }
    }

    private suspend fun restoreExistingManga(manga: Manga, dbManga: Manga): Manga {
        val newer = if (manga.version > dbManga.version) manga else dbManga
        // A backup does not carry the existing row's update/cover scheduling state.
        val merged = dbManga.copyFrom(newer).copy(
            favorite = dbManga.favorite || manga.favorite,
            initialized = dbManga.initialized || manga.initialized,
            dateAdded = RestoreConflictPolicy.restoredDateAdded(
                dbManga.favorite,
                dbManga.dateAdded,
                dbManga.favoriteModifiedAt,
                manga.favorite,
                manga.dateAdded,
                manga.favoriteModifiedAt,
                isSync,
            ),
        )
        return updateManga(merged)
    }

    private fun Manga.copyFrom(newer: Manga): Manga {
        return this.copy(
            favorite = this.favorite || newer.favorite,
            // SY -->
            ogTitle = newer.ogTitle,
            ogAuthor = newer.ogAuthor,
            ogArtist = newer.ogArtist,
            ogDescription = newer.ogDescription,
            ogGenre = newer.ogGenre,
            ogThumbnailUrl = newer.ogThumbnailUrl,
            ogStatus = newer.ogStatus,
            // SY <--
            chapterFlags = newer.chapterFlags,
            viewerFlags = newer.viewerFlags,
            updateStrategy = newer.updateStrategy,
            // KMK -->
            notes = newer.notes,
            memo = newer.memo,
            // KMK <--
            initialized = this.initialized || newer.initialized,
            version = newer.version,
        )
    }

    suspend fun updateManga(manga: Manga): Manga {
        handler.await(true) {
            mangasQueries.update(
                source = manga.source,
                url = manga.url,
                // SY -->
                artist = manga.ogArtist,
                author = manga.ogAuthor,
                description = manga.ogDescription,
                genre = manga.ogGenre?.joinToString(separator = ", "),
                title = manga.ogTitle,
                status = manga.ogStatus,
                thumbnailUrl = manga.ogThumbnailUrl,
                // SY <--
                favorite = manga.favorite,
                lastUpdate = manga.lastUpdate,
                nextUpdate = null,
                calculateInterval = null,
                initialized = manga.initialized,
                viewer = manga.viewerFlags,
                chapterFlags = manga.chapterFlags,
                coverLastModified = manga.coverLastModified,
                dateAdded = manga.dateAdded,
                mangaId = manga.id,
                updateStrategy = manga.updateStrategy.let(UpdateStrategyColumnAdapter::encode),
                version = manga.version,
                isSyncing = 1,
                notes = manga.notes,
                memo = manga.memo.let(MemoColumnAdapter::encode),
            )
        }
        return manga
    }

    private suspend fun restoreNewManga(
        manga: Manga,
    ): Manga {
        return manga.copy(
            id = insertManga(manga),
        )
    }

    private suspend fun restoreChapters(manga: Manga, backupChapters: List<BackupChapter>) {
        if (backupChapters.isEmpty()) return
        val localChapters = getChaptersByMangaId.awaitStrict(manga.id, applyFilter = false)
        val localByUrl = localChapters.groupBy { it.url }
        // KMK -->
        val incoming = backupChapters.map {
            require(it.hasValidBookmarkVersion()) { "Invalid bookmark revision" }
            it.toChapterImpl().copy(mangaId = manga.id)
        }
        // KMK <--
        val incomingByUrl = incoming.groupBy { it.url }
        if (!isSync) {
            val duplicates = incomingByUrl.filterValues { it.size > 1 }
            duplicates.keys.toCollection(manualAmbiguousHistoryUrls)
            duplicates.forEach { (url, rows) ->
                manualIncomingIdentities[url] = rows.map { BackupHistoryChapterIdentity.from(it) }
            }
        }

        // A native backup can contain duplicate URLs in legacy databases.
        // Do not roll back unrelated chapters or the favorite because of one URL.
        // KMK -->
        val matches = if (isSync) {
            SyncChapterRestorePolicy.match(incoming, localChapters)
        } else {
            buildList<Pair<Chapter, Chapter?>> {
                for ((url, chapters) in incomingByUrl) {
                    currentCoroutineContext().ensureActive()
                    val local = localByUrl[url].orEmpty()
                    if (chapters.size == 1 && local.size <= 1) {
                        add(chapters.single() to local.singleOrNull())
                        continue
                    }
                    // Only use additional identity fields when the URL alone is ambiguous.
                    // Never delete or arbitrarily choose a local duplicate.
                    val incomingKeys = chapters.groupBy { Triple(it.name, it.scanlator?.ifBlank { null }, it.chapterNumber.toFloat()) }
                    val localKeys = local.groupBy { Triple(it.name, it.scanlator?.ifBlank { null }, it.chapterNumber.toFloat()) }
                    for ((key, copies) in incomingKeys) {
                        val candidates = localKeys[key].orEmpty()
                        if (candidates.isEmpty()) {
                            // An empty target has no competing local identity: preserve every backup row.
                            copies.forEach { add(it to null) }
                        } else if (copies.size == 1 && candidates.size == 1) {
                            add(copies.single() to candidates.single())
                        } else if (ManualChapterRestorePolicy.sameRows(copies, candidates)) {
                            // Repeated import of identical duplicate rows: nothing to write or guess.
                            continue
                        } else {
                            // KMK --> Publication time survives transfer between devices; local fetch time and order may differ.
                            val incomingDates = copies.groupingBy { it.dateUpload }.eachCount()
                            val localDates = candidates.groupBy { it.dateUpload }
                            val matchedIds = mutableSetOf<Long>()
                            val exactMatches = copies.map { chapter ->
                                val identity = BackupHistoryChapterIdentity.from(chapter)
                                val published = chapter.dateUpload.takeIf { it > 0L && incomingDates[it] == 1 }
                                val localChapter = published?.let { localDates[it]?.singleOrNull() }
                                    ?: candidates.filter(identity::matchesExact).singleOrNull()
                                chapter to localChapter
                            }
                            // KMK <--
                            // Never assign two incoming rows to one local row or guess by list order.
                            val matchCounts = exactMatches.mapNotNull { it.second?.id }.groupingBy { it }.eachCount()
                            for ((chapter, localChapter) in exactMatches) {
                                if (localChapter != null && matchCounts[localChapter.id] == 1 && matchedIds.add(localChapter.id)) {
                                    add(chapter to localChapter)
                                } else {
                                    manualChapterConflicts++
                                }
                            }
                        }
                    }
                }
            }
        }

        // Compare the actual SQL result with the local row, including changes to the bookmark revision alone.
        val (existingChapters, newChapters) = matches
            .mapNotNull { (chapter, local) ->
                when {
                    local == null -> chapter
                    isSync -> SyncChapterRestorePolicy.merge(chapter, local).takeUnless { it == local }
                    else -> RestoreConflictPolicy.mergeManualProgress(chapter, local).takeUnless { it == local }
                }
            }
            .partition { it.id > 0 }
        // KMK <--

        insertNewChapters(newChapters)
        updateExistingChapters(existingChapters)
        // KMK -->
        if (isSync) {
            val restored = if (newChapters.isEmpty()) {
                matches
            } else {
                SyncChapterRestorePolicy.match(incoming, getChaptersByMangaId.awaitStrict(manga.id, applyFilter = false))
            }
            syncedChapterTargets = restored.map { (chapter, local) ->
                SyncChapterRestorePolicy.RestoredChapter(chapter, checkNotNull(local).id)
            }.groupBy { it.incoming.url }
        }
        // KMK <--
    }

    private suspend fun insertNewChapters(chapters: List<Chapter>) {
        handler.await(true) {
            chapters.forEach { chapter ->
                chaptersQueries.insert(
                    chapter.mangaId,
                    chapter.url,
                    chapter.name,
                    chapter.scanlator,
                    chapter.read,
                    chapter.bookmark,
                    chapter.lastPageRead,
                    chapter.chapterNumber,
                    chapter.sourceOrder,
                    chapter.dateFetch,
                    chapter.dateUpload,
                    chapter.version,
                    chapter.memo,
                    // KMK -->
                    chapter.bookmarkVersion,
                    // KMK <--
                )
            }
        }
    }

    private suspend fun updateExistingChapters(chapters: List<Chapter>) {
        handler.await(true) {
            chapters.forEach { chapter ->
                // KMK -->
                if (isSync) {
                    chaptersQueries.updateSyncChapterState(
                        name = chapter.name,
                        scanlator = chapter.scanlator,
                        chapterNumber = chapter.chapterNumber,
                        read = chapter.read,
                        bookmark = chapter.bookmark,
                        lastPageRead = chapter.lastPageRead,
                        sourceOrder = chapter.sourceOrder,
                        dateUpload = chapter.dateUpload,
                        version = chapter.version,
                        memo = chapter.memo,
                        bookmarkVersion = chapter.bookmarkVersion,
                        chapterId = chapter.id,
                    )
                } else {
                    chaptersQueries.update(
                        mangaId = null,
                        url = null,
                        name = null,
                        scanlator = null,
                        read = chapter.read,
                        bookmark = chapter.bookmark,
                        lastPageRead = chapter.lastPageRead,
                        chapterNumber = null,
                        dateFetch = null,
                        sourceOrder = chapter.sourceOrder,
                        dateUpload = chapter.dateUpload,
                        chapterId = chapter.id,
                        version = chapter.version,
                        isSyncing = 1,
                        memo = chapter.memo.let(MemoColumnAdapter::encode),
                        bookmarkVersion = chapter.bookmarkVersion,
                    )
                }
                // KMK <--
            }
        }
    }

    /**
     * Inserts manga and returns id
     *
     * @return id of [Manga], null if not found
     */
    private suspend fun insertManga(manga: Manga): Long {
        return handler.awaitOneExecutable(true) {
            // KMK --> Old custom overrides are keyed by the numeric row ID.
            val highestId = mangasQueries.highestMangaId().executeAsOneOrNull() ?: 0L
            val newId = checkNotNull(setCustomMangaInfo.nextMangaId(highestId, handler::legacyMangaSequence)) {
                "Cannot safely allocate a manga ID"
            }
            mangasQueries.insert(
                newId = newId,
                // KMK <--
                source = manga.source,
                url = manga.url,
                // SY -->
                artist = manga.ogArtist,
                author = manga.ogAuthor,
                description = manga.ogDescription,
                genre = manga.ogGenre,
                title = manga.ogTitle,
                status = manga.ogStatus,
                thumbnailUrl = manga.ogThumbnailUrl,
                // SY <--
                favorite = manga.favorite,
                lastUpdate = manga.lastUpdate,
                nextUpdate = 0L,
                calculateInterval = 0L,
                initialized = manga.initialized,
                viewerFlags = manga.viewerFlags,
                chapterFlags = manga.chapterFlags,
                coverLastModified = manga.coverLastModified,
                dateAdded = manga.dateAdded,
                updateStrategy = manga.updateStrategy,
                version = manga.version,
                notes = manga.notes,
                memo = manga.memo,
            )
            mangasQueries.selectLastInsertedRowId()
        }
    }

    // KMK -->
    private suspend fun restoreMangaDetails(
        manga: Manga,
        backup: BackupManga,
        backupCategories: CategoryTargets,
    ) {
        restoreStage = "categories"
        restoreCategories(manga, backup, backupCategories)
        restoreStage = "chapters"
        restoreChapters(manga, backup.chapters)
        restoreStage = "tracking"
        restoreTracking(manga, backup)
        restoreStage = "history"
        restoreHistory(manga, backup.history)
        restoreStage = "scanlators"
        restoreExcludedScanlators(manga, backup.excludedScanlators)
        restoreStage = "fetch_interval"
        updateManga.awaitUpdateFetchInterval(manga, now, currentFetchWindow)
        // SY -->
        restoreStage = "merged"
        restoreMergedMangaReferencesForManga(manga.id, backup.mergedMangaReferences)
        restoreStage = "flat_metadata"
        backup.flatMetadata?.let { restoreFlatMetadata(manga.id, it) }
        // SY <--
    }
    // KMK <--

    // KMK -->
    private suspend fun restoreCategories(
        manga: Manga,
        backup: BackupManga,
        backupCategories: CategoryTargets,
    ) {
        if (backupCategories.isEmpty || (backup.categories.isEmpty() && backup.categoryLinks.isEmpty())) return
        val ids = backupCategories.resolve(backup.categories + backup.categoryLinks.map { it.order })
        check(BackupLinkPolicy.validCategories(backup) { it in ids }) { "Invalid category link revision" }
        val incoming = backup.categories.mapNotNullTo(mutableSetOf()) { ids[it] }
        val links = backup.categoryLinks.map { it.copy(order = ids.getValue(it.order)) }

        handler.await(true) {
            val current = categoriesQueries.getSyncCategoryIdsByMangaIds(listOf(manga.id)).executeAsList()
                .map { it.category_id }
            val local = sync_linksQueries.getCategoryLinks(listOf(manga.id)).executeAsList().map {
                BackupCategoryLink(it.category_id, it.revision, it.removed)
            }
            val active = current.toSet()
            val result = LinkRestorePolicy.categories(
                active,
                local,
                incoming,
                links,
                isSync,
                hasIdentities = backupCategories.hasIdentities,
            )
            if (current.size != active.size) {
                // Repair duplicate rows from older databases only when a category is restored.
                mangas_categoriesQueries.deleteMangaCategoryByMangaId(manga.id)
                result.active.forEach { categoryId -> mangas_categoriesQueries.insert(manga.id, categoryId) }
            } else if (active != result.active) {
                for (id in active - result.active) mangas_categoriesQueries.deleteMangaCategory(manga.id, id)
                for (id in result.active - active) mangas_categoriesQueries.insert(manga.id, id)
            }
            for (link in result.writes) {
                sync_linksQueries.putCategoryLink(manga.id, link.order, link.revision, link.removed)
            }
        }
    }
    // KMK <--

    private suspend fun restoreHistory(manga: Manga, backupHistory: List<BackupHistory>) {
        if (backupHistory.isEmpty()) return
        handler.await(inTransaction = true) {
            // KMK -->
            val historyByUrl = backupHistory.groupBy { it.url }
            val chapterIds = mutableMapOf<String, MutableList<Long>>()
            for (urls in historyByUrl.keys.chunked(400)) {
                currentCoroutineContext().ensureActive()
                for (row in chaptersQueries.getHistoryChapterIdsByMangaAndUrls(manga.id, urls).executeAsList()) {
                    chapterIds.getOrPut(row.url, { mutableListOf() }).add(row._id)
                }
            }
            val needsDisambiguation = historyByUrl.keys.any { url ->
                url in manualAmbiguousHistoryUrls || chapterIds[url].orEmpty().size > 1 ||
                    historyByUrl.getValue(url).any { it.chapterIdentity != null }
            }
            val candidatesByUrl = if (needsDisambiguation) {
                getChaptersByMangaId.awaitStrict(manga.id, applyFilter = false).groupBy { it.url }
            } else {
                emptyMap()
            }
            // No chapter ID exists for a missing release. Only wider clears can cover it.
            val ownerResetAt by lazy(LazyThreadSafetyMode.NONE) {
                maxOf(
                    requireNotNull(historyQueries.getGlobalHistoryResetAt().executeAsOne()),
                    historyQueries.getMangaHistoryResetAt(listOf(manga.id)).executeAsOneOrNull()?.reset_at_millis ?: 0L,
                )
            }
            val resolvedHistory = mutableMapOf<Long, MutableList<BackupHistory>>()
            for ((chapterUrl, copies) in historyByUrl) {
                currentCoroutineContext().ensureActive()
                val ids = chapterIds[chapterUrl].orEmpty()
                val ambiguous = ids.size > 1 || chapterUrl in manualAmbiguousHistoryUrls
                for (copy in copies) {
                    val identity = copy.chapterIdentity
                    val target = when {
                        // KMK -->
                        isSync && identity == null && !ambiguous && syncedChapterTargets[chapterUrl].isNullOrEmpty() -> ids.singleOrNull()
                        isSync -> SyncChapterRestorePolicy.historyTarget(
                            copy,
                            syncedChapterTargets[chapterUrl].orEmpty(),
                            candidatesByUrl[chapterUrl].orEmpty(),
                        )
                        // KMK <--
                        !ambiguous && identity == null -> ids.singleOrNull()
                        identity != null -> {
                            val candidates = candidatesByUrl[chapterUrl].orEmpty()
                            val repeatedRelease = manualIncomingIdentities[chapterUrl].orEmpty().count(identity::sameRelease) > 1 ||
                                copies.count { it.chapterIdentity?.let(identity::sameRelease) == true } > 1
                            if (repeatedRelease) {
                                // KMK --> Match history with the same one-to-one evidence as its chapter.
                                val published = identity.dateUpload.takeIf { date ->
                                    date > 0 && manualIncomingIdentities[chapterUrl].orEmpty().count {
                                        identity.sameRelease(it) && it.dateUpload == date
                                    } == 1
                                }
                                val byDate = published?.let { date -> candidates.singleOrNull { identity.matchesRelease(it) && it.dateUpload == date } }
                                (byDate ?: candidates.filter(identity::matchesExact).singleOrNull())?.id
                                // KMK <--
                            } else {
                                identity.resolve(candidates)?.id
                            }
                        }
                        else -> {
                            // Legacy URL-only history: an already-recorded session can prove its exact owner.
                            val owners = mutableSetOf<Long>()
                            var valid = true
                            for (session in copy.readingSessions) {
                                ReadingSessionRestorePolicy.validateSession(session)
                                val existing = historyQueries.getReadingSessionById(session.id).executeAsOneOrNull() ?: continue
                                if (existing.chapter_id !in ids || existing.ended_at_millis != session.endedAtMillis ||
                                    existing.duration_millis != session.durationMillis
                                ) {
                                    valid = false
                                    break
                                }
                                owners.add(existing.chapter_id)
                            }
                            if (valid) owners.singleOrNull() else null
                        }
                    }
                    if (target == null) {
                        if (isSync && LocalHistoryResetPolicy.afterReset(copy, ownerResetAt) == null) continue
                        // The remote snapshot retains history until this device has its chapter.
                        when {
                            isSync -> syncDeferredHistoryRows++
                            ids.isEmpty() -> missingHistoryChapters++
                            else -> manualHistoryConflicts++
                        }
                        continue
                    }
                    if (!isSync && copy.readingSessions.any { session ->
                            val existing = historyQueries.getReadingSessionById(session.id).executeAsOneOrNull()
                            existing != null && (
                                existing.chapter_id != target ||
                                    existing.ended_at_millis != session.endedAtMillis ||
                                    existing.duration_millis != session.durationMillis
                                )
                        }
                    ) {
                        manualHistoryConflicts++
                        continue
                    }
                    resolvedHistory.getOrPut(target) { mutableListOf() }.add(copy)
                }
            }
            // Read again inside the same transaction as the write. An explicit archive restore
            // may bring old records back, but it must never remove this device's clear time.
            val resets = if (isSync) historyResetTimes(resolvedHistory.keys) else emptyMap()
            for ((chapterId, entries) in resolvedHistory) {
                currentCoroutineContext().ensureActive()
                val resetAt = resets[chapterId]
                val copies = if (resetAt == null) entries else entries.mapNotNull { LocalHistoryResetPolicy.afterReset(it, resetAt) }
                if (copies.isEmpty()) continue
                // KMK <--
                val readAt = copies.maxOf { it.lastRead }.coerceAtLeast(0L)
                val duration = copies.maxOf { it.readDuration }.coerceAtLeast(0L)
                historyQueries.restoreHistorySnapshot(chapterId, Date(readAt), duration)
                for (session in copies.flatMap { it.readingSessions }.distinct()) {
                    ReadingSessionRestorePolicy.validateSession(session)
                    val existing = historyQueries.getReadingSessionById(session.id).executeAsOneOrNull()
                    if (existing != null) {
                        check(
                            existing.chapter_id == chapterId &&
                                existing.ended_at_millis == session.endedAtMillis &&
                                existing.duration_millis == session.durationMillis,
                        ) { "Conflicting imported reading session" }
                    } else {
                        // KMK --> A retained pre-clear duration must not absorb new reading time.
                        if (resetAt != null) historyQueries.upsert(chapterId, Date(readAt), session.durationMillis)
                        // KMK <--
                        historyQueries.insertReadingSession(chapterId, session.id, session.endedAtMillis, session.durationMillis)
                    }
                }
                val recorded = historyQueries.getRecordedSessionDuration(chapterId).executeAsOne()
                // The first upsert already applied the requested duration.
                if (recorded > duration || readAt == 0L) {
                    // Keep the existing reset/null-timestamp semantics.
                    historyQueries.restoreHistorySnapshot(chapterId, Date(readAt), maxOf(recorded, duration))
                }
            }
        }
    }

    // KMK -->
    private suspend fun restoreTracking(manga: Manga, backup: BackupManga) {
        if (backup.tracking.isEmpty() && backup.trackLinks.isEmpty()) return
        TrackerRestorePolicy.validate(backup.tracking)
        check(BackupLinkPolicy.validTracks(backup)) { "Invalid tracker link revision" }
        val localTracks = getTracks.awaitStrict(manga.id)
        val current = localTracks.associateBy { it.trackerId }
        check(current.size == localTracks.size) { "Ambiguous local tracker identity" }
        val incoming = backup.tracking.associateBy { it.syncId.toLong() }
        val links = backup.trackLinks.groupBy { it.syncId }

        handler.await(true) {
            val local = sync_linksQueries.getTrackLinks(listOf(manga.id)).executeAsList()
                .groupBy({ it.sync_id }) { BackupTrackLink(it.sync_id, it.remote_id, it.revision, it.removed) }
            for (id in incoming.keys + links.keys) {
                val previous = current[id]
                val result = LinkRestorePolicy.binding(
                    previous,
                    local[id].orEmpty(),
                    incoming[id]?.getTrackImpl(),
                    links[id].orEmpty(),
                    isSync,
                )
                val track = result.track
                if (previous != null && previous.remoteId != track?.remoteId) {
                    check(isSync && result.writes.any { it.removed && it.syncId == id && it.mediaId == previous.remoteId })
                    manga_syncQueries.delete(manga.id, id)
                }
                if (track != null && track != previous) {
                    if (track.remoteId != previous?.remoteId) {
                        insertTrackRow(track.copy(id = 0, mangaId = manga.id))
                    } else {
                        manga_syncQueries.update(
                            track.mangaId,
                            track.trackerId,
                            track.remoteId,
                            track.libraryId,
                            track.title,
                            track.lastChapterRead,
                            track.totalChapters,
                            track.status,
                            track.score,
                            track.remoteUrl,
                            track.startDate,
                            track.finishDate,
                            track.private,
                            track.id,
                        )
                    }
                }
                for (link in result.writes) {
                    sync_linksQueries.putTrackLink(manga.id, id, link.mediaId, link.revision, link.removed)
                }
            }
        }
    }
    // KMK <--

    // SY -->
    /**
     * Restore the categories from Json
     *
     * @param mergeMangaId the merge manga for the references
     * @param backupMergedMangaReferences the list of backup manga references for the merged manga
     */
    private suspend fun restoreMergedMangaReferencesForManga(
        mergeMangaId: Long,
        backupMergedMangaReferences: List<BackupMergedMangaReference>,
    ) {
        if (backupMergedMangaReferences.isEmpty()) return
        handler.await(inTransaction = true) {
            // Identity is scoped to the actual parent and includes the child source.
            val existing = mergedQueries.selectByMergeId(mergeMangaId, MergedMangaMapper::map)
                .executeAsList().groupBy { it.mangaSourceId to it.mangaUrl }
            val incoming = backupMergedMangaReferences
                .map(EXHMigrations::migrateBackupMergedMangaReference)
                .groupBy { it.mangaSourceId to it.mangaUrl }

            for ((identity, copies) in incoming) {
                check(copies.distinct().size == 1) { "Conflicting backup merged references" }
                val reference = copies.first()
                val localCopies = existing[identity].orEmpty()
                check(localCopies.size <= 1) { "Ambiguous local merged references" }
                check(
                    mangasQueries.countMangaByUrlAndSource(reference.mangaUrl, reference.mangaSourceId)
                        .executeAsOne() <= 1L,
                ) { "Ambiguous merged child identity" }
                val child = mangasQueries.getMangaByUrlAndSource(
                    reference.mangaUrl,
                    reference.mangaSourceId,
                    MangaMapper::mapManga,
                ).executeAsOneOrNull()

                val local = localCopies.singleOrNull()
                if (local != null) {
                    // Retain local settings. Resolve an orphan only to the exact identity.
                    if (child != null) {
                        check(local.mangaId == null || local.mangaId == child.id) {
                            "Conflicting merged child binding"
                        }
                        if (local.mangaId == null) mergedQueries.relinkMissingChild(child.id, local.id)
                    }
                    continue
                }

                // Keep unresolved relationships rather than silently dropping them.
                mergedQueries.insert(
                    infoManga = reference.isInfoManga,
                    getChapterUpdates = reference.getChapterUpdates,
                    chapterSortMode = reference.chapterSortMode.toLong(),
                    chapterPriority = reference.chapterPriority.toLong(),
                    downloadChapters = reference.downloadChapters,
                    mergeId = mergeMangaId,
                    mergeUrl = reference.mergeUrl,
                    mangaId = child?.id,
                    mangaUrl = reference.mangaUrl,
                    mangaSource = reference.mangaSourceId,
                )
            }
        }
    }

    private suspend fun restoreFlatMetadata(mangaId: Long, backupFlatMetadata: BackupFlatMetadata) {
        insertFlatMetadata.restoreIfMissing(backupFlatMetadata.getFlatMetadata(mangaId))
    }

    // SY <--

    /**
     * Restores the excluded scanlators for the manga.
     *
     * @param manga the manga whose excluded scanlators have to be restored.
     * @param excludedScanlators the excluded scanlators to restore.
     */
    private suspend fun restoreExcludedScanlators(manga: Manga, excludedScanlators: List<String>) {
        if (excludedScanlators.isEmpty()) return
        val existingExcludedScanlators = handler.awaitList {
            excluded_scanlatorsQueries.getExcludedScanlatorsByMangaId(manga.id)
            // KMK -->
        }.toSet()
        val toInsert = excludedScanlators.toSet().subtract(existingExcludedScanlators)
        if (toInsert.isNotEmpty()) {
            handler.await(inTransaction = true) {
                // KMK <--
                toInsert.forEach {
                    excluded_scanlatorsQueries.insert(manga.id, it)
                }
            }
        }
    }
}
