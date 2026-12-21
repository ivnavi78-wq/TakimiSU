package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.ChapterRequestPolicy
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.withLock
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MergedMangaReference
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val manga: Manga,
    private val source: Source,
    // SY -->
    private val sourceManager: SourceManager,
    private val readerPrefs: ReaderPreferences,
    private val mergedReferences: List<MergedMangaReference>,
    private val mergedManga: Map<Long, Manga>?,
    // SY <--
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(
        chapter: ReaderChapter,
        // SY -->
        page: Int? = null,
        // SY <--
        // KMK -->
        foreground: Boolean = false,
        // KMK <--
    ) {
        chapter.loadMutex.withLock {
            withIOContext {
                // KMK --> Keep an obsolete preload from holding the chapter mutex through a socket timeout.
                val attempt = chapter.beginLoad(currentCoroutineContext().job) ?: return@withIOContext
                // KMK <--
                val timing = TakimiTimings.begin(TakimiTimings.Metric.CHAPTER_LOAD)
                var createdLoader: PageLoader? = null
                try {
                    attempt.previousLoader?.recycle()
                    currentCoroutineContext().ensureActive()
                    val loader = getPageLoader(chapter, foreground && (page ?: 0) <= 0)
                    createdLoader = loader
                    if (!chapter.attachLoader(attempt, loader)) {
                        throw CancellationException("Chapter load retired")
                    }

                    val pages = loader.getPages()
                        .onEach { it.chapter = chapter }

                    if (pages.isEmpty()) {
                        throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                    }

                    val startPage = if (!chapter.chapter.read || readerPrefs.preserveReadingPosition().get() || page != null) {
                        page ?: chapter.chapter.last_page_read
                    } else {
                        null
                    }

                    currentCoroutineContext().ensureActive()
                    if (!chapter.finishLoad(attempt, loader, pages, startPage)) {
                        throw CancellationException("Chapter load retired")
                    }
                    val dataPath = when (loader) {
                        is HttpPageLoader -> loader.diagnosticPageListPath
                        is DownloadPageLoader -> "download"
                        is ArchivePageLoader -> "local_archive"
                        is EpubPageLoader -> "local_epub"
                        is DirectoryPageLoader -> "local_directory"
                        else -> null
                    }
                    TakimiTimings.finish(timing, units = pages.size, dataPath = dataPath)
                } catch (e: Throwable) {
                    // KMK -->
                    val reason = (e as? PageListFailure)?.reason
                    val reported = when (reason) {
                        PageListRecovery.Failure.MISSING_PAGES -> IllegalStateException(context.stringResource(KMR.strings.reader_pages_missing), e)
                        PageListRecovery.Failure.NULL_DATA -> IllegalStateException(context.stringResource(KMR.strings.reader_pages_invalid), e)
                        null -> e
                    }
                    TakimiTimings.finish(
                        timing,
                        if (e is CancellationException) "cancelled" else reason?.code ?: "threw",
                        dataPath = (createdLoader as? HttpPageLoader)?.diagnosticPageListPath,
                        reasonCounts = if (timing != null && createdLoader is HttpPageLoader && e !is CancellationException) {
                            mapOf((reason?.code ?: ChapterRequestPolicy.reason(e)) to 1)
                        } else {
                            null
                        },
                    )
                    chapter.failLoad(attempt, reported)
                    // KMK <--
                    try {
                        createdLoader?.recycle()
                    } catch (cleanupError: Exception) {
                        reported.addSuppressed(cleanupError)
                    }
                    throw reported
                }
            }
        }
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private suspend fun getPageLoader(chapter: ReaderChapter, allowRecovery: Boolean): PageLoader {
        // KMK -->
        val chapterManga: Manga
        val chapterSource: Source
        if (source is MergedSource) {
            val ownerId = chapter.chapter.manga_id
            chapterManga = mergedManga?.get(ownerId) ?: error("Manga for merged chapter was null")
            check(mergedReferences.any { it.mangaId == ownerId && it.mangaSourceId == chapterManga.source }) {
                "Missing source reference for merged chapter"
            }
            chapterSource = sourceManager.getOrStub(chapterManga.source)
        } else {
            chapterManga = manga
            chapterSource = source
        }

        if (chapterSource is LocalSource) {
            return when (val format = chapterSource.getFormat(chapter.chapter)) {
                is Format.Directory -> DirectoryPageLoader(format.file)
                is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
            }
        }

        val downloaded = chapter.chapter.toDomainChapter()?.let {
            downloadManager.findChapterForReading(chapterManga, it, chapterSource)
        }
        return when {
            downloaded != null -> DownloadPageLoader(downloaded, downloadManager)
            chapterSource is HttpSource -> HttpPageLoader(chapter, chapterSource, chapterManga.takeIf { allowRecovery })
            chapterSource is StubSource -> error(context.stringResource(MR.strings.source_not_installed, chapterSource.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
        // KMK <--
    }
}
