package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.work.ExistingWorkPolicy
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import exh.log.xLogE
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.extension
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * This class is used to manage chapter downloads in the application. It must be instantiated once
 * and retrieved through dependency injection. You can use this class to queue new chapters or query
 * downloaded chapters.
 */
class DownloadManager(
    private val context: Context,
    private val provider: DownloadProvider = Injekt.get(),
    private val cache: DownloadCache = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
) {

    /**
     * Downloader whose only task is to download chapters.
     */
    private val downloader = Downloader(context, provider, cache)

    val isRunning: Boolean
        get() = downloader.isRunning

    /**
     * Queue to delay the deletion of a list of chapters until triggered.
     */
    private val pendingDeleter = DownloadPendingDeleter(context)
    private val renameJournal get() = provider.renameJournal
    private val chapterRefreshGates = List(64) { Mutex() }

    /** Serializes the metadata commit and its rename intent for the same title. */
    internal suspend fun <T> withChapterRefreshGate(mangaId: Long, block: suspend () -> T): T {
        val index = (mangaId.hashCode() and Int.MAX_VALUE) % chapterRefreshGates.size
        return chapterRefreshGates[index].withLock { block() }
    }

    private fun hasPendingRenames(mangaId: Long): Boolean = renameJournal.forManga(mangaId)?.isNotEmpty() != false

    private fun protectedRenameIds(mangaId: Long, chapters: List<Chapter>): Set<Long> =
        provider.protectedRenameChapterIds(chapters, renameJournal.forManga(mangaId))

    val queueState
        get() = downloader.queueState

    // For use by DownloadService only
    // KMK -->
    internal suspend fun awaitQueueRestoration() = downloader.awaitQueueRestoration()
    // KMK <--
    fun downloaderStart() = downloader.start()
    fun downloaderStop(reason: String? = null) = downloader.stop(reason)

    // KMK --> WorkManager can reschedule a system-interrupted request.
    internal fun pauseWorkerDownloads() = downloader.pause()
    // KMK <--

    val isDownloaderRunning
        get() = DownloadJob.isRunningFlow(context)

    /**
     * Tells the downloader to begin downloads.
     */
    fun startDownloads() {
        if (downloader.isRunning) return

        if (DownloadJob.isRunning(context)) {
            downloader.start()
        } else {
            DownloadJob.start(context)
        }
    }

    /**
     * Tells the downloader to pause downloads.
     */
    fun pauseDownloads() {
        downloader.pause()
        downloader.stop()
    }

    /**
     * Empties the download queue.
     */
    fun clearQueue() {
        downloader.clearQueue()
        downloader.stop()
    }

    /**
     * Returns the download from queue if the chapter is queued for download
     * else it will return null which means that the chapter is not queued for download
     *
     * @param chapterId the chapter to check.
     */
    fun getQueuedDownloadOrNull(chapterId: Long): Download? {
        return queueState.value.find { it.chapter.id == chapterId }
    }

    // KMK -->
    suspend fun startDownloadNow(chapterId: Long) {
        withIOContext {
            val download = getQueuedDownloadOrNull(chapterId) ?: Download.fromChapterId(chapterId) ?: return@withIOContext
            if (!downloader.prioritizeDownloads(listOf(download))) return@withIOContext
            startDownloads()
        }
    }
    // KMK <--

    // KMK -->
    internal fun reorderQueue(order: (List<Download>) -> List<Download>) = downloader.reorderQueue(order)
    // KMK <--

    /**
     * Tells the downloader to enqueue the given list of chapters.
     *
     * @param manga the manga of the chapters.
     * @param chapters the list of chapters to enqueue.
     * @param autoStart whether to start the downloader after enqueing the chapters.
     */
    fun downloadChapters(manga: Manga, chapters: List<Chapter>, autoStart: Boolean = true) {
        downloader.queueChapters(manga, chapters, autoStart)
    }

    fun downloadSmartAheadChapters(manga: Manga, chapters: List<Chapter>) {
        val protected = protectedRenameIds(manga.id, chapters)
        downloader.queueChapters(manga, chapters.filterNot { it.id in protected }, autoStart = true, smartAhead = true)
    }

    // KMK -->
    internal fun interruptForReader(chapterId: Long) = downloader.interruptForReader(chapterId)

    internal fun discardReaderHold(entry: RestoredDownload) = downloader.discardReaderHold(entry)

    internal fun resumeReaderHolds(entries: List<RestoredDownload>) {
        if (downloader.resumeReaderHolds(entries) && !downloader.isRunning) {
            DownloadJob.start(context, ExistingWorkPolicy.KEEP)
        }
    }
    // KMK <--

    private suspend fun hasExclusiveDownloadFolder(
        manga: Manga,
        source: Source,
        sourceName: String = provider.getSourceDirName(source),
        mangaName: String = provider.getMangaDirName(manga.ogTitle),
    ): Boolean =
        MigrationDownloadCleanupPolicy.hasExclusiveName(
            sourceName,
            (sourceManager.getAll() + sourceManager.getStubSources())
                .filter { it.id != source.id && !it.isLocal() }
                .map(provider::getSourceDirName),
        ) &&
            MigrationDownloadCleanupPolicy.hasExclusiveName(
                mangaName,
                Injekt.get<MangaRepository>().getMangaBySourceId(manga.source)
                    .filter { it.id != manga.id }
                    .map { provider.getMangaDirName(it.ogTitle) },
            )

    // KMK --> Re-query a file's current revision. Directories use the existing inventory checks.
    private suspend fun DownloadRenameJournal.Entry.matchesRevision(file: UniFile, verifyBytes: Boolean = true): Boolean =
        if (artifactIsDirectory) {
            file.isDirectory && !file.isFile
        } else {
            file.isFile && !file.isDirectory && matchesArchive(file.length(), file.lastModified()) &&
                archiveSha256 != null && (!verifyBytes || archiveDigest(checkNotNull(archiveLength)) { file.openInputStream() } == archiveSha256)
        }
    // KMK <--

    /**
     * Reader-only fallback for a committed rename intent. Never infer old
     * ownership from a similar filename, and never rename or delete here.
     */
    internal suspend fun findChapterForReading(manga: Manga, chapter: Chapter, source: Source): UniFile? = withIOContext {
        if (chapter.mangaId != manga.id || source.id != manga.source) return@withIOContext null
        provider.findChapterDir(chapter.name, chapter.scanlator, chapter.url, manga.ogTitle, source)?.let {
            return@withIOContext it
        }
        if (source.isLocal() || source is MergedSource) return@withIOContext null
        val entry = renameJournal.forManga(manga.id)?.singleOrNull {
            it.matchesOwner(manga) && it.matchesNext(chapter)
        } ?: return@withIOContext null
        try {
            val mangaRepository = Injekt.get<MangaRepository>()
            val chapterRepository = Injekt.get<ChapterRepository>()
            val owner = mangaRepository.getMangaByIdOrNull(manga.id) ?: return@withIOContext null
            val live = chapterRepository.getChapterById(chapter.id) ?: return@withIOContext null
            if (!entry.matchesOwner(owner) || !entry.matchesNext(live) ||
                !sourceManager.isInitialized.value || sourceManager.getOrStub(source.id) != source
            ) {
                return@withIOContext null
            }
            if (!hasExclusiveDownloadFolder(owner, source)) return@withIOContext null
            val otherNames = chapterRepository.getChapterByMangaId(owner.id, false)
                .filter { it.id != live.id }
                .flatMap { provider.getValidChapterDirNames(it.name, it.scanlator, it.url) }
            if (!MigrationDownloadCleanupPolicy.hasExclusiveName(entry.artifactName, otherNames)) return@withIOContext null
            if (downloader.hasQueuedDownloads(owner.id)) return@withIOContext null
            val inventory = provider.inventoryForRename(owner, source) ?: return@withIOContext null
            val old = provider.findObservedRenameArtifact(inventory, entry) ?: return@withIOContext null
            // KMK -->
            if (!entry.matchesRevision(old)) return@withIOContext null
            // KMK <--
            currentCoroutineContext().ensureActive()
            if (renameJournal.forManga(manga.id)?.contains(entry) != true) return@withIOContext null
            old
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.WARN) { "Could not resolve pending downloaded chapter for reading" }
            null
        }
    }

    /**
     * Builds the page list of a downloaded chapter.
     *
     * @param source the source of the chapter.
     * @param manga the manga of the chapter.
     * @param chapter the downloaded chapter.
     * @return the list of pages from the chapter.
     */
    fun buildPageList(source: Source, manga: Manga, chapter: Chapter): List<Page> {
        val chapterDir = provider.findChapterDir(
            chapter.name,
            chapter.scanlator,
            chapter.url,
            // SY -->
            manga.ogTitle,
            // SY <--
            source,
        )
        return buildPageList(chapterDir)
    }

    internal fun buildPageList(chapterDir: UniFile?): List<Page> {
        val files = chapterDir?.listFiles().orEmpty()
            .filter { it.isFile && ImageUtil.isImage(it.name) { it.openInputStream() } }

        if (files.isEmpty()) {
            throw Exception(context.stringResource(MR.strings.page_list_empty_error))
        }

        return files.sortedBy { it.name }
            .mapIndexed { i, file ->
                Page(i, uri = file.uri).apply { status = Page.State.Ready }
            }
    }

    /**
     * Returns true if the chapter is downloaded.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param sourceId the id of the source of the chapter.
     * @param skipCache whether to skip the directory cache and check in the filesystem.
     */
    fun isChapterDownloaded(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        sourceId: Long,
        skipCache: Boolean = false,
    ): Boolean {
        return cache.isChapterDownloaded(chapterName, chapterScanlator, chapterUrl, mangaTitle, sourceId, skipCache)
    }

    /**
     * Returns the amount of downloaded chapters.
     */
    fun getDownloadCount(): Int {
        return cache.getTotalDownloadCount()
    }

    /**
     * Returns the amount of downloaded chapters for a manga.
     *
     * @param manga the manga to check.
     */
    fun getDownloadCount(manga: Manga): Int {
        return cache.getDownloadCount(manga)
    }

    // KMK -->
    fun cancelQueuedDownloads(downloads: List<Download>, wholeSeries: Boolean = false) =
        downloader.cancelSelection(downloads, wholeSeries)
    // KMK <--

    /**
     * Deletes the directories of a list of downloaded chapters.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    fun deleteChapters(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        // KMK -->
        /** Ignore categories exclusion */
        ignoreCategoryExclusion: Boolean = false,
        // KMK <--
    ) {
        launchIO {
            val filteredChapters = getChaptersToDelete(
                chapters,
                manga,
                // KMK -->
                ignoreCategoryExclusion,
                // KMK <--
            )
            val protected = if (!ignoreCategoryExclusion && !source.isLocal()) {
                protectedRenameIds(manga.id, filteredChapters)
            } else {
                emptySet()
            }
            val deletable = filteredChapters.filterNot { it.id in protected }
            if (deletable.isEmpty()) return@launchIO

            SmartAheadDownloadPlanner.unmarkAutoDownloaded(deletable.map { it.id })
            removeFromDownloadQueue(deletable)

            val (mangaDir, chapterDirs) = provider.findChapterDirs(deletable, manga, source)
            chapterDirs.forEach { it.delete() }
            cache.removeChapters(deletable, manga)

            // Delete manga directory if empty
            if (mangaDir?.listFiles()?.isEmpty() == true) {
                deleteManga(manga, source, removeQueued = false)
            }
        }
    }

    /**
     * Deletes the directory of a downloaded manga.
     *
     * @param manga the manga to delete.
     * @param source the source of the manga.
     * @param removeQueued whether to also remove queued downloads.
     */
    fun deleteManga(manga: Manga, source: Source, removeQueued: Boolean = true) {
        launchIO {
            SmartAheadDownloadPlanner.revokeMangaOwnership(manga.id)
            if (!removeQueued && !source.isLocal() && hasPendingRenames(manga.id)) return@launchIO
            if (removeQueued) {
                downloader.removeFromQueue(manga)
            }
            provider.findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source)?.delete()
            cache.removeManga(manga)

            // KMK -->
            if (source.isLocal()) return@launchIO
            // KMK <--

            // Delete source directory if empty
            val sourceDir = provider.findSourceDir(source)
            if (sourceDir?.listFiles()?.isEmpty() == true) {
                sourceDir.delete()
                cache.removeSource(source)
            }
        }
    }

    // KMK -->
    private data class MigrationFile(val name: String, val length: Long, val modified: Long)

    /** A title folder may also contain manual files, old aliases or partly downloaded chapters. */
    private suspend fun migrationFiles(manga: Manga, source: Source, folder: UniFile): Map<String, MigrationFile>? {
        val chapters = Injekt.get<ChapterRepository>().getChapterByMangaId(manga.id)
        val inventory = provider.inventoryForRename(manga, source) ?: return null
        if (inventory.directory?.uri != folder.uri) return null
        val owners = chapters.flatMap { chapter ->
            provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
                .map { name -> name to chapter.id }
        }.groupBy { MigrationDownloadCleanupPolicy.nameKey(it.first) }
        val observed = mutableMapOf<String, MigrationFile>()
        val seen = mutableSetOf<Long>()
        fun remember(file: UniFile, name: String): Boolean {
            val length = file.length()
            val modified = file.lastModified()
            if (!file.isFile || file.isDirectory || modified <= 0L || length <= 0L) return false
            return observed.put(file.uri.toString(), MigrationFile(name, length, modified)) == null
        }
        for (file in inventory.files) {
            currentCoroutineContext().ensureActive()
            val name = file.name ?: return null
            val owner = owners[MigrationDownloadCleanupPolicy.nameKey(name)]?.singleOrNull() ?: return null
            if (owner.first != name || !seen.add(owner.second)) return null
            if (file.isFile) {
                if (!name.endsWith(".cbz", ignoreCase = true) || !remember(file, name)) return null
                continue
            }
            if (!file.isDirectory) return null
            val pages = file.listFiles() ?: return null
            val names = pages.map { page ->
                val pageName = page.name ?: return null
                if (pageName != tachiyomi.core.metadata.comicinfo.COMIC_INFO_FILE &&
                    pageName != eu.kanade.tachiyomi.util.storage.DiskUtil.NOMEDIA_FILE &&
                    !ImageUtil.isImage(pageName)
                ) {
                    return null
                }
                if (!remember(page, pageName)) return null
                pageName
            }
            val pageCount = names.mapNotNull { Downloader.existingPageKey(it) }.distinct().size
            if (!Downloader.hasCompletePages(names, pageCount)) return null
        }
        return observed
    }

    /**
     * Optional cleanup after committed migration. Never enqueue a delayed title-based
     * deletion: if ownership or the folder is uncertain, retain the downloads.
     * The migration caller holds the mutation gate; other writers are not all gated.
     */
    internal suspend fun cleanupMigratedDownloads(
        removedOriginal: Manga,
        savedDestination: Manga,
        source: Source,
    ): Boolean = withChapterRefreshGate(removedOriginal.id) {
        cleanupMigratedDownloadsLocked(removedOriginal, savedDestination, source)
    }

    private suspend fun cleanupMigratedDownloadsLocked(
        removedOriginal: Manga,
        savedDestination: Manga,
        source: Source,
    ): Boolean = withIOContext {
        if (source !is HttpSource || source is MergedSource || source.isLocal() ||
            source.id != removedOriginal.source || removedOriginal.favorite ||
            !savedDestination.favorite || removedOriginal.id == savedDestination.id
        ) {
            return@withIOContext false
        }

        val repository = Injekt.get<MangaRepository>()
        val sourceName = provider.getSourceDirName(source)
        val mangaName = provider.getMangaDirName(removedOriginal.ogTitle)
        val sourceDir = provider.findSourceDir(source) ?: return@withIOContext false
        val folder = sourceDir.findFile(mangaName) ?: return@withIOContext false
        if (!sourceDir.isDirectory || !folder.isDirectory || sourceDir.name != sourceName || folder.name != mangaName) {
            return@withIOContext false
        }

        fun idle() = !downloader.isRunning && !downloader.hasQueuedDownloads()

        fun sourceUnambiguous(): Boolean =
            sourceManager.isInitialized.value && sourceManager.get(source.id) === source &&
                MigrationDownloadCleanupPolicy.hasExclusiveName(
                    sourceName,
                    (sourceManager.getAll() + sourceManager.getStubSources())
                        .filter { it.id != source.id && !it.isLocal() }
                        .map(provider::getSourceDirName),
                )

        if (!idle() || !sourceUnambiguous() || hasPendingRenames(removedOriginal.id)) return@withIOContext false
        val observed = migrationFiles(removedOriginal, source, folder) ?: return@withIOContext false
        val otherNames = repository.getMangaBySourceId(removedOriginal.source)
            .filter { it.id != removedOriginal.id }
            .map { provider.getMangaDirName(it.ogTitle) }
        if (!MigrationDownloadCleanupPolicy.hasExclusiveName(mangaName, otherNames)) return@withIOContext false

        // Read ownership after the potentially large alias lookup.
        if (repository.getMangaByIdOrNull(removedOriginal.id) != removedOriginal ||
            repository.getMangaByIdOrNull(savedDestination.id) != savedDestination
        ) {
            return@withIOContext false
        }
        val bridgeOwned = TakimiChapterBridgeStore.exportLinksStrict().any {
            it.primaryMangaId == removedOriginal.id || it.bridgeMangaId == removedOriginal.id
        }
        if (bridgeOwned) return@withIOContext false
        currentCoroutineContext().ensureActive()
        // Resolve again after suspending database reads; never delete a newly selected
        // directory or use cached ownership from the beginning of migration.
        if (!idle() || !sourceUnambiguous() || hasPendingRenames(removedOriginal.id) ||
            provider.getSourceDirName(source) != sourceName ||
            provider.getMangaDirName(removedOriginal.ogTitle) != mangaName ||
            provider.findSourceDir(source)?.uri != sourceDir.uri ||
            provider.findMangaDir(removedOriginal.ogTitle, source)?.uri != folder.uri
        ) {
            return@withIOContext false
        }
        if (repository.getMangaByIdOrNull(removedOriginal.id) != removedOriginal ||
            repository.getMangaByIdOrNull(savedDestination.id) != savedDestination ||
            migrationFiles(removedOriginal, source, folder) != observed ||
            !idle() || !sourceUnambiguous() || hasPendingRenames(removedOriginal.id)
        ) {
            return@withIOContext false
        }
        currentCoroutineContext().ensureActive()
        if (!folder.delete()) {
            cache.invalidateCache()
            return@withIOContext false
        }
        SmartAheadDownloadPlanner.revokeMangaOwnership(removedOriginal.id)
        cache.removeManga(removedOriginal)
        true
    }
    // KMK <--

    private fun removeFromDownloadQueue(chapters: List<Chapter>) {
        val wasRunning = downloader.isRunning
        if (wasRunning) {
            downloader.pause()
        }

        downloader.removeFromQueue(chapters)

        if (wasRunning) {
            if (queueState.value.isEmpty()) {
                downloader.stop()
            } else if (queueState.value.isNotEmpty()) {
                downloader.start()
            }
        }
    }

    // SY -->
    /**
     * return the list of all manga folders
     */
    fun getMangaFolders(source: Source): List<UniFile> {
        return provider.findSourceDir(source)?.listFiles()?.toList().orEmpty()
    }

    /**
     * Deletes the directories of chapters that were read or have no match
     *
     * @param allChapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     * @param source the source of the chapters.
     */
    suspend fun cleanupChapters(
        allChapters: List<Chapter>,
        manga: Manga,
        source: Source,
        removeRead: Boolean,
        removeNonFavorite: Boolean,
    ): Int {
        if (source.isLocal() || source.id != manga.source) return 0
        if (downloader.hasQueuedDownloads(manga.id)) return 0
        val current = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>().await(manga.id) ?: return 0
        if (current.source != manga.source || current.url != manga.url || current.ogTitle != manga.ogTitle) return 0
        val mangaFolder = provider.findMangaDir(current.ogTitle, source) ?: return 0

        // Physical directories are title-based, not manga-ID-based. Never remove
        // a folder that may be shared by two DB entries.
        val aliases = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
            .getMangaBySourceId(current.source).any {
                it.id != current.id && provider.getMangaDirName(it.ogTitle)
                    .equals(provider.getMangaDirName(current.ogTitle), ignoreCase = true)
            }
        if (aliases) return 0
        var cleaned = 0
        if (removeNonFavorite && !current.favorite) {
            if (hasPendingRenames(current.id)) return 0
            // Only explicit non-favorite cleanup may remove the entire folder.
            val count = mangaFolder.listFiles()?.size ?: return 0
            SmartAheadDownloadPlanner.revokeMangaOwnership(current.id)
            if (mangaFolder.delete()) {
                cache.removeManga(current)
                cleaned = 1 + count
            }
            return cleaned
        }

        // Unknown files are not proof of obsolete chapter data. Leave them for review.
        if (removeRead && current.favorite) {
            cleaned += deleteOldReadChapters(allChapters.filter { it.read }, current, source).size
        }
        if (!hasPendingRenames(current.id) && mangaFolder.listFiles()?.isEmpty() == true && mangaFolder.delete()) {
            cache.removeManga(current)
        }
        return cleaned
    }
    // SY <--

    /**
     * Adds a list of chapters to be deleted later.
     *
     * @param chapters the list of chapters to delete.
     * @param manga the manga of the chapters.
     */
    suspend fun enqueueChaptersToDelete(chapters: List<Chapter>, manga: Manga) {
        pendingDeleter.addChapters(getChaptersToDelete(chapters, manga), manga)
    }

    /**
     * Triggers the execution of the deletion of pending chapters.
     */
    fun deletePendingChapters() {
        val pendingChapters = pendingDeleter.getPendingChapters()
        for ((manga, chapters) in pendingChapters) {
            val source = sourceManager.get(manga.source) ?: continue
            deleteChapters(chapters, manga, source)
        }
    }

    /**
     * Renames source download folder
     *
     * @param oldSource the old source.
     * @param newSource the new source.
     */
    fun renameSource(oldSource: Source, newSource: Source) {
        val oldFolder = provider.findSourceDir(oldSource) ?: return
        val newName = provider.getSourceDirName(newSource)

        if (oldFolder.name == newName) return
        SmartAheadDownloadPlanner.revokeSourceOwnership(oldSource.id)

        // KMK -->
        if (!renameDownloadFolder(oldFolder, newName)) {
            logcat(LogPriority.ERROR) { "Failed to rename source download folder: ${oldFolder.name}" }
        }
        // KMK <--
    }

    /**
     * Renames manga download folder
     *
     * @param manga the manga
     * @param newTitle the new manga title.
     */
    suspend fun renameManga(manga: Manga, newTitle: String) {
        val source = sourceManager.getOrStub(manga.source)
        val oldFolder = provider.findMangaDir(/* KMK --> */ manga.ogTitle /* KMK --> */, source) ?: return
        val newName = provider.getMangaDirName(newTitle)

        if (oldFolder.name == newName) return

        SmartAheadDownloadPlanner.revokeMangaOwnership(manga.id)
        // just to be safe, don't allow downloads for this manga while renaming it
        downloader.removeFromQueue(manga)

        // KMK -->
        if (renameDownloadFolder(oldFolder, newName)) {
            cache.renameManga(manga, oldFolder, newTitle)
        } else {
            logcat(LogPriority.ERROR) { "Failed to rename manga download folder: ${oldFolder.name}" }
        }
        // KMK <--
    }

    // KMK -->
    private fun renameDownloadFolder(folder: UniFile, newName: String): Boolean {
        val originalName = folder.name ?: return false
        if (originalName == newName) return true
        if (!originalName.equals(newName, ignoreCase = true)) return folder.renameTo(newName)

        val parent = folder.parentFile ?: return false
        val temporaryName = newName + Downloader.TMP_DIR_SUFFIX
        if (parent.findFile(temporaryName) != null || !folder.renameTo(temporaryName)) return false

        // Once the original is out of the way, a remaining target belongs to another folder.
        if (parent.findFile(newName) == null && folder.renameTo(newName) && folder.name == newName) return true
        if (parent.findFile(originalName) == null && folder.renameTo(originalName) && folder.name == originalName) {
            return false
        }
        logcat(LogPriority.ERROR) { "Could not restore download folder '$originalName'; current name: ${folder.name}" }
        return false
    }
    // KMK <--

    /**
     * Renames an already downloaded chapter
     *
     * @param source the source of the manga.
     * @param manga the manga of the chapter.
     * @param oldChapter the existing chapter with the old name.
     * @param newChapter the target chapter with the new name.
     */
    suspend fun renameChapter(source: Source, manga: Manga, oldChapter: Chapter, newChapter: Chapter) {
        val oldNames = provider.getValidChapterDirNames(oldChapter.name, oldChapter.scanlator, oldChapter.url)
        val mangaDir = provider.getMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source).getOrElse { e ->
            logcat(LogPriority.ERROR, e) { "Manga download folder doesn't exist. Skipping renaming after source sync" }
            return
        }

        // Assume there's only 1 version of the chapter name formats present
        val oldDownload = oldNames.asSequence()
            .mapNotNull { mangaDir.findFile(it) }
            .firstOrNull() ?: return

        var newName = provider.getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
        if (oldDownload.isFile && oldDownload.extension == "cbz") {
            newName += ".cbz"
        }

        if (oldDownload.name == newName) return
        SmartAheadDownloadPlanner.unmarkAutoDownloaded(listOf(oldChapter.id, newChapter.id))

        if (oldDownload.renameTo(newName)) {
            cache.removeChapter(oldChapter, manga)
            cache.addChapter(newName, mangaDir, manga)
        } else {
            logcat(LogPriority.ERROR) { "Could not rename downloaded chapter: ${oldNames.joinToString()}" }
        }
    }

    // KMK -->
    /**
     * Missing chapters can still own queued downloads, files or page bookmarks.
     * Read the folder once per title and retain candidates on a failed inventory.
     * This is an observation, not a lock on external storage or the reader.
     */
    internal suspend fun protectedMissingChapterIds(
        manga: Manga,
        source: Source,
        missing: List<Chapter>,
    ): Set<Long> = withIOContext {
        if (missing.isEmpty()) return@withIOContext emptySet()
        val allIds = missing.map { it.id }.toSet()
        if (source.id != manga.source || sourceManager.get(source.id) !== source) return@withIOContext allIds
        try {
            if (TakimiChapterBridgeStore.exportLinksStrict().any {
                    it.primaryMangaId == manga.id || it.bridgeMangaId == manga.id
                }
            ) {
                return@withIOContext allIds
            }
            val bookmarked = TakimiPageBookmarkStore.exportAllStrict().asSequence()
                .filter { it.mangaId == manga.id }
                .map { it.chapterId }
                .toSet()
            // Unresolved persisted downloads may still own files or chapter rows.
            if (downloader.hasQueuedDownloads(manga.id)) return@withIOContext allIds
            val protected = protectedRenameIds(manga.id, missing)
            val queued = queueState.value.map { it.chapter.id }.toSet()
            val dir = provider.findMangaDir(manga.ogTitle, source)
            val names = if (dir == null) {
                emptySet()
            } else {
                val files = dir.listFiles() ?: return@withIOContext allIds
                files.map { file ->
                    val name = file.name ?: return@withIOContext allIds
                    MigrationDownloadCleanupPolicy.nameKey(name.removeSuffix(Downloader.TMP_DIR_SUFFIX))
                }.toSet()
            }
            missing.filter { chapter ->
                currentCoroutineContext().ensureActive()
                chapter.id in bookmarked || chapter.id in queued || chapter.id in protected ||
                    provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).any {
                        MigrationDownloadCleanupPolicy.nameKey(it) in names
                    } ||
                    isChapterDownloaded(chapter.name, chapter.scanlator, chapter.url, manga.ogTitle, manga.source)
            }.map { it.id }.toSet()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.WARN) { "Missing chapter ownership inventory failed; retaining chapters" }
            allIds
        }
    }

    /**
     * Before committing a changed chapter filename, record the observed old
     * artifact. If its ownership or journal is uncertain, keep the old DB name.
     * Only changed names are inspected, with a single inventory per title.
     */
    internal suspend fun prepareChapterRenames(
        manga: Manga,
        source: Source,
        before: List<Chapter>,
        candidates: List<Pair<Chapter, Chapter>>,
    ): Set<Long> = withIOContext {
        if (candidates.isEmpty() || source.isLocal() || source !is HttpSource || source is MergedSource) {
            return@withIOContext emptySet()
        }
        val all = candidates.map { it.first.id }.toSet()
        if (source.id != manga.source || sourceManager.get(source.id) !== source || !sourceManager.isInitialized.value ||
            downloader.hasQueuedDownloads(manga.id)
        ) {
            return@withIOContext all
        }
        try {
            val pending = renameJournal.forManga(manga.id) ?: return@withIOContext all
            val inventory = provider.inventoryForRename(manga, source) ?: return@withIOContext all
            if (inventory.files.isEmpty() && pending.isEmpty()) return@withIOContext emptySet()
            val additions = mutableListOf<DownloadRenameJournal.Entry>()
            val blocked = mutableSetOf<Long>()
            val existing = pending.associateBy { it.chapterId }
            fun names(chapter: Chapter) = provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
            val ownersByName by lazy {
                before.flatMap { chapter ->
                    names(chapter).map { MigrationDownloadCleanupPolicy.nameKey(it) to chapter.id }
                }.groupBy({ it.first }, { it.second })
            }
            val filesByName = inventory.files.groupBy { MigrationDownloadCleanupPolicy.nameKey(checkNotNull(it.name)) }
            val pendingOwners = pending.groupBy { MigrationDownloadCleanupPolicy.nameKey(it.artifactName) }
            val nextOwners by lazy {
                candidates.flatMap { (_, next) ->
                    names(next).map { MigrationDownloadCleanupPolicy.nameKey(it) to next.id }
                }.groupBy({ it.first }, { it.second })
            }
            for ((previous, next) in candidates) {
                currentCoroutineContext().ensureActive()
                val entry = existing[previous.id]
                if (entry != null) {
                    // KMK -->
                    val observed = provider.findObservedRenameArtifact(inventory, entry)
                    if (!entry.matchesOwner(manga) || !entry.matchesPrevious(previous) || !entry.matchesNext(next) ||
                        observed == null || !entry.matchesRevision(observed)
                    ) {
                        blocked += previous.id
                    }
                    // KMK <--
                    continue
                }
                val oldNames = names(previous).toSet()
                val oldKeys = oldNames.map(MigrationDownloadCleanupPolicy::nameKey).toSet()
                val nextNames = names(next).toSet()
                val nextKeys = nextNames.map(MigrationDownloadCleanupPolicy::nameKey).toSet()
                if ((oldKeys + nextKeys).any { key -> pendingOwners[key].orEmpty().any { it.chapterId != previous.id } }) {
                    blocked += previous.id
                    continue
                }
                val matches = oldKeys.flatMap { filesByName[it].orEmpty() }.distinctBy { it.uri }
                val temporary = oldNames.any {
                    MigrationDownloadCleanupPolicy.nameKey(it.removeSuffix(".cbz") + Downloader.TMP_DIR_SUFFIX) in filesByName
                }
                if (temporary) {
                    blocked += previous.id
                    continue
                }
                val nextMatches = nextKeys.flatMap { filesByName[it].orEmpty() }.distinctBy { it.uri }
                if (nextMatches.any { target -> matches.none { it.uri == target.uri } }) {
                    blocked += previous.id
                    continue
                }
                if (matches.isEmpty()) continue
                val artifact = matches.singleOrNull()
                val artifactName = artifact?.name
                val directory = inventory.directory
                if (artifact == null || artifactName == null || directory == null || artifactName !in oldNames ||
                    (!artifact.isDirectory && (!artifact.isFile || !artifactName.endsWith(".cbz", ignoreCase = true))) ||
                    ownersByName[MigrationDownloadCleanupPolicy.nameKey(artifactName)].orEmpty().any { it != previous.id }
                ) {
                    blocked += previous.id
                    continue
                }
                if (nextKeys.any { key ->
                        ownersByName[key].orEmpty().any { it != previous.id } ||
                            nextOwners[key].orEmpty().any { it != previous.id }
                    }
                ) {
                    blocked += previous.id
                    continue
                }
                if (artifactName in nextNames) continue
                // KMK --> Keep the current chapter name if this provider does not expose a revision.
                val isDirectory = artifact.isDirectory
                val length = if (isDirectory) null else artifact.length()
                val modified = if (isDirectory) null else artifact.lastModified()
                if (!isDirectory && ((length ?: 0L) <= 0L || (modified ?: 0L) <= 0L)) {
                    blocked += previous.id
                    continue
                }
                val digest = length?.let { archiveDigest(it) { artifact.openInputStream() } }
                if (!isDirectory && (digest == null || artifact.length() != length || artifact.lastModified() != modified)) {
                    blocked += previous.id
                    continue
                }
                // KMK <--
                additions += DownloadRenameJournal.Entry(
                    mangaId = manga.id,
                    sourceId = manga.source,
                    mangaUrl = manga.url,
                    mangaTitle = manga.ogTitle,
                    chapterId = previous.id,
                    chapterUrl = previous.url,
                    previousName = previous.name,
                    previousScanlator = previous.scanlator,
                    nextName = next.name,
                    nextScanlator = next.scanlator,
                    directoryUri = directory.uri.toString(),
                    artifactUri = artifact.uri.toString(),
                    artifactName = artifactName,
                    // KMK -->
                    artifactIsDirectory = isDirectory,
                    archiveLength = length,
                    archiveModified = modified,
                    archiveSha256 = digest,
                    // KMK <--
                )
            }
            if (additions.isNotEmpty()) {
                if (!hasExclusiveDownloadFolder(manga, source) || !renameJournal.record(additions)) {
                    blocked += additions.map { it.chapterId }
                }
            }
            blocked
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            logcat(LogPriority.WARN) { "Could not prepare downloaded chapter rename; retaining old metadata" }
            all
        }
    }

    /** Called under the existing per-title chapter refresh gate. */
    internal suspend fun recoverChapterRenames(manga: Manga, source: Source, before: List<Chapter>) = withIOContext {
        if (source.isLocal()) return@withIOContext
        val pending = renameJournal.forManga(manga.id) ?: return@withIOContext
        if (pending.isEmpty()) return@withIOContext
        val chapterRepository = Injekt.get<ChapterRepository>()
        for (entry in pending) {
            currentCoroutineContext().ensureActive()
            if (!entry.matchesOwner(manga)) continue
            try {
                val saved = chapterRepository.getChapterById(entry.chapterId) ?: continue
                if (entry.matchesPrevious(saved)) {
                    // A previous refresh may have failed before its database commit.
                    // The per-title refresh gate prevents another refresh from
                    // committing this intent while it is being reconciled.
                    val owner = Injekt.get<MangaRepository>().getMangaByIdOrNull(manga.id) ?: continue
                    if (!entry.matchesOwner(owner) || sourceManager.get(source.id) !== source ||
                        downloader.hasQueuedDownloads(owner.id)
                    ) {
                        continue
                    }
                    val inventory = provider.inventoryForRename(owner, source) ?: continue
                    val artifact = provider.findObservedRenameArtifact(inventory, entry) ?: continue
                    val oldNames = provider.getValidChapterDirNames(saved.name, saved.scanlator, saved.url)
                    if (artifact.name !in oldNames) continue
                    val latest = chapterRepository.getChapterById(entry.chapterId) ?: continue
                    if (entry.matchesPrevious(latest)) renameJournal.finish(entry)
                    continue
                }
                if (!entry.matchesNext(saved)) continue
                val previous = saved.copy(name = entry.previousName, scanlator = entry.previousScanlator)
                if (renameChapterAfterRefresh(source, manga, previous, saved, before, entry)) {
                    renameJournal.finish(entry)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.WARN) { "Downloaded chapter rename recovery deferred" }
            }
        }
    }

    /**
     * Post-commit rename for source refresh. Keep the old file when either path
     * has multiple possible owners; never create folders or replace a target.
     */
    private suspend fun renameChapterAfterRefresh(
        source: Source,
        manga: Manga,
        previous: Chapter,
        next: Chapter,
        before: List<Chapter>,
        entry: DownloadRenameJournal.Entry,
    ): Boolean = withIOContext {
        if (!entry.matchesOwner(manga) || !entry.matchesPrevious(previous) || !entry.matchesNext(next)) return@withIOContext false
        if (source !is HttpSource || source is MergedSource || source.isLocal() ||
            source.id != manga.source || previous.mangaId != manga.id || previous.url != next.url ||
            previous.id <= 0L
        ) {
            return@withIOContext false
        }
        fun idle() = !downloader.hasQueuedDownloads(manga.id)
        if (!idle() || sourceManager.get(source.id) !== source) return@withIOContext false
        val mangaRepository = Injekt.get<MangaRepository>()
        val chapterRepository = Injekt.get<ChapterRepository>()
        val sourceName = provider.getSourceDirName(source)
        val mangaName = provider.getMangaDirName(manga.ogTitle)
        if (!sourceManager.isInitialized.value || !hasExclusiveDownloadFolder(manga, source, sourceName, mangaName)) {
            return@withIOContext false
        }

        val current = mangaRepository.getMangaByIdOrNull(manga.id) ?: return@withIOContext false
        if (current.source != manga.source || current.url != manga.url || current.ogTitle != manga.ogTitle) {
            return@withIOContext false
        }
        val chapters = chapterRepository.getChapterByMangaId(manga.id, false)
        val saved = chapters.singleOrNull { it.id == previous.id } ?: return@withIOContext false
        if (saved.url != next.url || saved.name != next.name || saved.scanlator.orEmpty() != next.scanlator.orEmpty()) {
            return@withIOContext false
        }
        val sourceDir = provider.findSourceDir(source) ?: return@withIOContext false
        val dir = sourceDir.findFile(mangaName) ?: return@withIOContext false
        if (!sourceDir.isDirectory || sourceDir.name != sourceName || !dir.isDirectory || dir.name != mangaName) {
            return@withIOContext false
        }

        fun validNames(chapter: Chapter) = provider.getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url)
        val oldNames = validNames(previous).toSet()
        val candidates = dir.listFiles()?.toList() ?: return@withIOContext false
        if (dir.uri.toString() != entry.directoryUri) return@withIOContext false
        val oldMatches = candidates.filter { it.name in oldNames }
        val newName = provider.getChapterDirName(saved.name, saved.scanlator, saved.url) +
            if (entry.artifactIsDirectory) "" else ".cbz"
        if (oldMatches.isEmpty()) {
            // Some SAF providers preserve document identity across renames.
            // Do not infer completion from a matching filename alone.
            val target = candidates.singleOrNull { it.name == newName && it.uri.toString() == entry.artifactUri }
            // KMK -->
            return@withIOContext target != null && entry.matchesRevision(target)
            // KMK <--
        }
        val old = oldMatches.singleOrNull() ?: return@withIOContext false
        val oldName = old.name ?: return@withIOContext false
        if (provider.findObservedRenameArtifact(DownloadProvider.RenameInventory(dir, candidates), entry)?.uri != old.uri) {
            return@withIOContext false
        }
        // KMK -->
        if (!entry.matchesRevision(old, verifyBytes = oldName == newName)) return@withIOContext false
        // KMK <--
        if (oldName == newName) return@withIOContext true
        val otherNames = (before.asSequence() + chapters.asSequence())
            .filter { it.id != previous.id }
            .flatMap { validNames(it).asSequence() }
            .toList()
        val siblingNames = candidates.filter { it.uri != old.uri }.map { it.name ?: return@withIOContext false }
        if (!MigrationDownloadCleanupPolicy.canRename(oldName, newName, otherNames, siblingNames)) {
            return@withIOContext false
        }
        currentCoroutineContext().ensureActive()
        // Last checks are deliberately non-suspending after the final DB read.
        val latest = chapterRepository.getChapterById(previous.id) ?: return@withIOContext false
        val latestOwner = mangaRepository.getMangaByIdOrNull(current.id) ?: return@withIOContext false
        if (latestOwner.source != current.source || latestOwner.url != current.url || latestOwner.ogTitle != current.ogTitle ||
            latest.mangaId != saved.mangaId || latest.url != saved.url || latest.name != saved.name ||
            latest.scanlator != saved.scanlator || !idle() || sourceManager.get(source.id) !== source ||
            provider.getSourceDirName(source) != sourceName || provider.getMangaDirName(current.ogTitle) != mangaName ||
            provider.findSourceDir(source)?.uri != sourceDir.uri ||
            provider.findMangaDir(current.ogTitle, source)?.uri != dir.uri ||
            dir.findFile(oldName)?.uri != old.uri || dir.findFile(newName) != null ||
            validNames(previous).toSet() != oldNames ||
            provider.getChapterDirName(saved.name, saved.scanlator, saved.url) + (if (old.isFile) ".cbz" else "") != newName
        ) {
            return@withIOContext false
        }
        // KMK --> Refresh the provider listing after the last DB reads. Never move a stale handle.
        val latestFiles = dir.listFiles()?.toList() ?: return@withIOContext false
        val observed = provider.findObservedRenameArtifact(DownloadProvider.RenameInventory(dir, latestFiles), entry)
            ?: return@withIOContext false
        val latestSiblings = latestFiles.filter { it.uri != observed.uri }.map { it.name ?: return@withIOContext false }
        if (!MigrationDownloadCleanupPolicy.canRename(oldName, newName, otherNames, latestSiblings) ||
            !entry.matchesRevision(observed) || !idle()
        ) {
            return@withIOContext false
        }
        currentCoroutineContext().ensureActive()
        SmartAheadDownloadPlanner.unmarkAutoDownloaded(listOf(previous.id))
        if (!observed.renameTo(newName)) {
            // KMK <--
            cache.invalidateCache()
            return@withIOContext false
        }
        val finalized = dir.findFile(newName)
        if (finalized == null || finalized.name != newName ||
            // KMK -->
            !entry.matchesRevision(finalized, verifyBytes = false) || dir.findFile(oldName) != null
            // KMK <--
        ) {
            cache.invalidateCache()
            return@withIOContext false
        }
        cache.removeChapter(previous, current)
        cache.addChapter(newName, dir, current)
        true
    }
    // KMK <--

    /**
     * Age-based cleanup only: never cancel a queued download, remove an empty manga
     * directory, or count a deletion that the filesystem did not confirm.
     */
    suspend fun deleteOldReadChapters(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
        readBeforeMillis: Long? = null,
    ): Set<Long> {
        if (source.isLocal() || source.id != manga.source || downloader.hasQueuedDownloads(manga.id)) {
            return emptySet()
        }
        val current = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>().await(manga.id)
            ?: return emptySet()
        if (!current.favorite || current.source != manga.source || current.url != manga.url ||
            current.ogTitle != manga.ogTitle
        ) {
            return emptySet()
        }
        val aliases = Injekt.get<tachiyomi.domain.manga.repository.MangaRepository>()
            .getMangaBySourceId(current.source).any {
                it.id != current.id && provider.getMangaDirName(it.ogTitle)
                    .equals(provider.getMangaDirName(current.ogTitle), ignoreCase = true)
            }
        if (aliases) return emptySet()
        val getChapter = Injekt.get<tachiyomi.domain.chapter.interactor.GetChapter>()
        val allChapters = Injekt.get<tachiyomi.domain.chapter.interactor.GetChaptersByMangaId>()
            .await(current.id, applyFilter = false)
        val namesByChapter by lazy {
            allChapters.map { it.id to provider.getValidChapterDirNames(it.name, it.scanlator, it.url) }
        }
        val protected = protectedRenameIds(current.id, chapters)
        val deleted = mutableSetOf<Long>()
        for (snapshot in chapters) {
            if (snapshot.id in protected) continue
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            val chapter = getChapter.await(snapshot.id) ?: continue
            if (!chapter.read || chapter.mangaId != current.id ||
                chapter.url != snapshot.url || chapter.name != snapshot.name ||
                chapter.scanlator != snapshot.scanlator || getQueuedDownloadOrNull(chapter.id) != null
            ) {
                continue
            }
            if (getChaptersToDelete(listOf(chapter), current).isEmpty()) continue
            val file = provider.findChapterDir(chapter.name, chapter.scanlator, chapter.url, current.ogTitle, source)
                ?: continue
            val name = file.name ?: continue
            if (namesByChapter.any { (id, names) ->
                    id != chapter.id && names.any { it.equals(name, ignoreCase = true) }
                }
            ) {
                continue
            }
            if (readBeforeMillis != null) {
                val latestRead = Injekt.get<tachiyomi.domain.history.interactor.GetHistory>().await(current.id)
                    .firstOrNull { it.chapterId == chapter.id }?.readAt?.time ?: continue
                if (latestRead !in 1L..readBeforeMillis) continue
            }
            if (downloader.hasQueuedDownloads(current.id) || protectedRenameIds(current.id, listOf(chapter)).isNotEmpty()) continue
            SmartAheadDownloadPlanner.unmarkAutoDownloaded(listOf(chapter.id))
            if (file.delete()) {
                cache.removeChapters(listOf(chapter), current)
                deleted += chapter.id
            }
        }
        return deleted
    }

    private suspend fun getChaptersToDelete(
        chapters: List<Chapter>,
        manga: Manga,
        // KMK -->
        /** Ignore categories exclusion */
        ignoreCategoryExclusion: Boolean = false,
        // KMK <--
    ): List<Chapter> {
        // KMK -->
        val filteredCategoryManga = if (ignoreCategoryExclusion) {
            chapters
        } else {
            // KMK <--
            // Retrieve the categories that are set to exclude from being deleted on read
            val categoriesToExclude = downloadPreferences.removeExcludeCategories().get().map(String::toLong).toSet()

            val categoriesForManga = getCategories.await(manga.id)
                .map { it.id }
                .ifEmpty { listOf(0) }
            if (categoriesForManga.intersect(categoriesToExclude).isNotEmpty()) {
                chapters.filterNot { it.read }
            } else {
                chapters
            }
        }

        return if (!downloadPreferences.removeBookmarkedChapters().get() &&
            // KMK -->
            // if manually deleting single chapter then will allow deleting bookmark chapter
            (chapters.size > 1 || !ignoreCategoryExclusion)
            // KMK <--
        ) {
            filteredCategoryManga.filterNot { it.bookmark }
        } else {
            filteredCategoryManga
        }
    }

    fun statusFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.statusFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }.asFlow(),
            )
        }

    fun progressFlow(): Flow<Download> = queueState
        .flatMapLatest { downloads ->
            downloads
                .map { download ->
                    download.progressFlow.drop(1).map { download }
                }
                .merge()
        }
        .onStart {
            emitAll(
                queueState.value.filter { download -> download.status == Download.State.DOWNLOADING }
                    .asFlow(),
            )
        }
}
