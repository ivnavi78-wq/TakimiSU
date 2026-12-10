package eu.kanade.domain.chapter.interactor

import eu.kanade.domain.chapter.model.copyFromSChapter
import eu.kanade.domain.chapter.model.toSChapter
import eu.kanade.domain.manga.interactor.GetExcludedScanlators
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import exh.source.isEhBasedManga
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.chapter.ChapterSanitizer
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.ShouldUpdateDbChapter
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.chapter.model.toChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.chapter.service.ChapterRecognition
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.isLocal
import java.lang.Long.max
import java.time.ZonedDateTime
import java.util.TreeSet

class SyncChaptersWithSource(
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val chapterRepository: ChapterRepository,
    private val shouldUpdateDbChapter: ShouldUpdateDbChapter,
    private val updateManga: UpdateManga,
    private val updateChapter: UpdateChapter,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getExcludedScanlators: GetExcludedScanlators,
    private val libraryPreferences: LibraryPreferences,
) {

    /**
     * Method to synchronize db chapters with source ones
     *
     * @param rawSourceChapters the chapters from the source.
     * @param manga the manga the chapters belong to.
     * @param source the source the manga belongs to.
     * @return Newly added chapters
     */
    suspend fun await(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean = false,
        fetchWindow: Pair<Long, Long> = Pair(0, 0),
    ): List<Chapter> = downloadManager.withChapterRefreshGate(manga.id) {
        awaitLocked(rawSourceChapters, manga, source, manualFetch, fetchWindow)
    }

    private suspend fun awaitLocked(
        rawSourceChapters: List<SChapter>,
        manga: Manga,
        source: Source,
        manualFetch: Boolean,
        fetchWindow: Pair<Long, Long>,
    ): List<Chapter> {
        if (rawSourceChapters.isEmpty() && !source.isLocal()) {
            throw NoChaptersException()
        }

        val now = ZonedDateTime.now()
        val nowMillis = now.toInstant().toEpochMilli()

        val sourceChapters = rawSourceChapters
            .distinctBy { it.url }
            .mapIndexed { i, sChapter ->
                // TakimiSU v2.6: clamp future upload dates so chapters never get stuck above "Today"
                val created = Chapter.create()
                    .copyFromSChapter(sChapter)
                    .copy(name = with(ChapterSanitizer) { sChapter.name.sanitize(manga.title) })
                    .copy(mangaId = manga.id, sourceOrder = i.toLong())
                if (created.dateUpload > nowMillis) created.copy(dateUpload = nowMillis) else created
            }

        val dbChapters = getChaptersByMangaId.awaitStrict(manga.id)
        downloadManager.recoverChapterRenames(manga, source, dbChapters)

        val newChapters = mutableListOf<Chapter>()
        val updatedChapters = mutableListOf<Chapter>()
        // KMK -->
        val pendingRenames = mutableListOf<Pair<Chapter, Chapter>>()
        // KMK <--
        // KMK -->
        val chapterIndex = ChapterRefreshUrlIndex(dbChapters, sourceChapters, Chapter::url)
        val removedChapters = if (source.isLocal()) {
            chapterIndex.removed
        } else {
            val protected = downloadManager.protectedMissingChapterIds(manga, source, chapterIndex.removed)
            chapterIndex.removed.filterNot { it.id in protected }
        }
        // KMK <--

        // Used to not set upload date of older chapters
        // to a higher value than newer chapters
        var maxSeenUploadDate = 0L

        for (sourceChapter in sourceChapters) {
            // KMK -->
            currentCoroutineContext().ensureActive()
            // KMK <--
            var chapter = sourceChapter

            // Update metadata from source if necessary.
            if (source is HttpSource) {
                val sChapter = chapter.toSChapter()
                @Suppress("DEPRECATION")
                source.prepareNewChapter(sChapter, manga.toSManga())
                chapter = chapter.copyFromSChapter(sChapter)
                if (chapter.dateUpload > nowMillis) {
                    chapter = chapter.copy(dateUpload = nowMillis)
                }
            }

            // Recognize chapter number for the chapter.
            val chapterNumber = ChapterRecognition.parseChapterNumber(
                manga.title,
                chapter.name,
                chapter.chapterNumber,
            )
            chapter = chapter.copy(chapterNumber = chapterNumber)

            val dbChapter = chapterIndex.firstExisting(chapter.url)

            if (dbChapter == null) {
                val toAddChapter = if (chapter.dateUpload == 0L) {
                    val altDateUpload = if (maxSeenUploadDate == 0L) nowMillis else maxSeenUploadDate
                    chapter.copy(dateUpload = altDateUpload)
                } else {
                    maxSeenUploadDate = max(maxSeenUploadDate, sourceChapter.dateUpload)
                    chapter
                }
                newChapters.add(toAddChapter)
            } else {
                if (shouldUpdateDbChapter.await(dbChapter, chapter)) {
                    var toChangeChapter = dbChapter.copy(
                        name = chapter.name,
                        chapterNumber = chapter.chapterNumber,
                        scanlator = chapter.scanlator,
                        sourceOrder = chapter.sourceOrder,
                        memo = chapter.memo,
                    )

                    if (chapter.dateUpload != 0L) {
                        toChangeChapter = toChangeChapter.copy(dateUpload = chapter.dateUpload)
                    }
                    if (dbChapter.name != toChangeChapter.name || dbChapter.scanlator.orEmpty() != toChangeChapter.scanlator.orEmpty()) {
                        pendingRenames += dbChapter to toChangeChapter
                    }
                    updatedChapters.add(toChangeChapter)
                }
            }
        }

        val blockedRenames = downloadManager.prepareChapterRenames(manga, source, dbChapters + newChapters, pendingRenames)
        if (blockedRenames.isNotEmpty()) {
            val previousById = pendingRenames.associate { it.first.id to it.first }
            for (index in updatedChapters.indices) {
                val updated = updatedChapters[index]
                if (updated.id !in blockedRenames) continue
                val previous = checkNotNull(previousById[updated.id])
                updatedChapters[index] = updated.copy(name = previous.name, scanlator = previous.scanlator)
            }
            updatedChapters.removeAll { updated -> previousById[updated.id] == updated }
        }

        // Return if there's nothing to add, delete, or update to avoid unnecessary db transactions.
        if (newChapters.isEmpty() && removedChapters.isEmpty() && updatedChapters.isEmpty()) {
            if (manualFetch || manga.fetchInterval == 0 || manga.nextUpdate < fetchWindow.first) {
                updateManga.awaitUpdateFetchInterval(
                    manga,
                    now,
                    fetchWindow,
                )
            }
            return emptyList()
        }

        val changedOrDuplicateReadUrls = mutableSetOf<String>()

        val deletedChapterNumbers = TreeSet<Double>()
        val deletedReadChapterNumbers = TreeSet<Double>()
        val deletedBookmarkedChapterNumbers = TreeSet<Double>()

        val readChapterNumbers = dbChapters
            .asSequence()
            .filter { it.read && it.isRecognizedNumber }
            .map { it.chapterNumber }
            .toSet()

        removedChapters.forEach { chapter ->
            if (chapter.read) deletedReadChapterNumbers.add(chapter.chapterNumber)
            if (chapter.bookmark) deletedBookmarkedChapterNumbers.add(chapter.chapterNumber)
            deletedChapterNumbers.add(chapter.chapterNumber)
        }

        val deletedChapterNumberDateFetchMap = removedChapters.sortedByDescending { it.dateFetch }
            .associate { it.chapterNumber to it.dateFetch }

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead().get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_NEW)

        // Date fetch is set in such a way that the upper ones will have bigger value than the lower ones
        // Sources MUST return the chapters from most to less recent, which is common.
        var itemOffset = 0L
        var updatedToAdd = newChapters.map { toAddItem ->
            var chapter = toAddItem.copy(dateFetch = (nowMillis - itemOffset++).coerceAtLeast(1L))

            if (chapter.chapterNumber in readChapterNumbers && markDuplicateAsRead) {
                changedOrDuplicateReadUrls.add(chapter.url)
                chapter = chapter.copy(read = true)
            }

            // For remote sources the repository retains missing user-owned rows.
            // Do not assign a bookmark or progress to another release by number alone.
            if (!source.isLocal() || !chapter.isRecognizedNumber || chapter.chapterNumber !in deletedChapterNumbers) return@map chapter

            chapter = chapter.copy(
                read = chapter.chapterNumber in deletedReadChapterNumbers,
                bookmark = chapter.chapterNumber in deletedBookmarkedChapterNumbers,
            )

            // Try to use the fetch date of the original entry to not pollute 'Updates' tab
            deletedChapterNumberDateFetchMap[chapter.chapterNumber]?.let {
                chapter = chapter.copy(dateFetch = it.coerceAtMost(nowMillis))
            }

            changedOrDuplicateReadUrls.add(chapter.url)

            chapter
        }

        // --> EXH (carry over reading progress)
        if (manga.isEhBasedManga()) {
            val hasNewChapters = updatedToAdd.any { it.url !in changedOrDuplicateReadUrls }
            if (hasNewChapters) {
                val max = dbChapters.maxOfOrNull { it.lastPageRead }
                if (max != null && max > 0) {
                    updatedToAdd = updatedToAdd.map {
                        if (it.url !in changedOrDuplicateReadUrls) {
                            it.copy(lastPageRead = max)
                        } else {
                            it
                        }
                    }
                }
            }
        }
        // <-- EXH

        // KMK -->
        updatedToAdd = chapterRepository.applySourceRefresh(
            manga = manga,
            expected = dbChapters,
            removedIds = removedChapters.map { it.id },
            added = updatedToAdd,
            updated = updatedChapters.map { it.toChapterUpdate() },
            preserveMissingState = !source.isLocal(),
        )
        // The durable intent is written before the DB commit. Recovery rechecks
        // the committed metadata and exact observed artifact before any move.
        downloadManager.recoverChapterRenames(manga, source, dbChapters)
        val excludedScanlators = getExcludedScanlators.await(manga.id).toHashSet()
        val releases = updatedToAdd.filterNot { it.url in changedOrDuplicateReadUrls || it.scanlator in excludedScanlators }
        // Source order indexes the deduplicated response. Ignore inferred dates and future dates clamped to now.
        val latestRelease = releases.asSequence()
            .map { sourceChapters[it.sourceOrder.toInt()].dateUpload }
            .filter { it in 1L until nowMillis }
            .maxOrNull()
        updateManga.awaitUpdateFetchInterval(manga, now, fetchWindow, latestRelease)
        // KMK <--

        // Set this manga as updated since chapters were changed
        // Note that last_update actually represents last time the chapter list changed at all
        updateManga.awaitUpdateLastUpdate(manga.id)

        // KMK -->
        return releases
        // KMK <--
    }
}
