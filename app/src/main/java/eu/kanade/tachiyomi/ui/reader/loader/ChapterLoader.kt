package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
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
    suspend fun loadChapter(chapter: ReaderChapter /* SY --> */, page: Int? = null/* SY <-- */) {
        chapter.loadMutex.withLock {
            withIOContext {
                val attempt = chapter.beginLoad() ?: return@withIOContext
                val timing = TakimiTimings.begin(TakimiTimings.Metric.CHAPTER_LOAD)
                var createdLoader: PageLoader? = null
                try {
                    attempt.previousLoader?.recycle()
                    currentCoroutineContext().ensureActive()
                    val loader = getPageLoader(chapter)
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
                    TakimiTimings.finish(timing, if (e is CancellationException) "cancelled" else "threw")
                    chapter.failLoad(attempt, e)
                    try {
                        createdLoader?.recycle()
                    } catch (cleanupError: Exception) {
                        e.addSuppressed(cleanupError)
                    }
                    throw e
                }
            }
        }
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private suspend fun getPageLoader(chapter: ReaderChapter): PageLoader {
        val dbChapter = chapter.chapter.toDomainChapter()
        val downloaded = if (source !is MergedSource && source !is LocalSource && dbChapter != null) {
            downloadManager.findChapterForReading(manga, dbChapter, source)
        } else {
            null
        }
        return when {
            // SY -->
            source is MergedSource -> {
                val mangaReference = mergedReferences.firstOrNull {
                    it.mangaId == chapter.chapter.manga_id
                } ?: error("Merge reference null")
                val source = sourceManager.get(mangaReference.mangaSourceId)
                    ?: error("Source ${mangaReference.mangaSourceId} was null")
                val manga = mergedManga?.get(chapter.chapter.manga_id) ?: error("Manga for merged chapter was null")
                val mergedDownload = dbChapter?.let { downloadManager.findChapterForReading(manga, it, source) }
                when {
                    mergedDownload != null -> DownloadPageLoader(
                        chapter = chapter,
                        manga = manga,
                        source = source,
                        downloadManager = downloadManager,
                        downloadProvider = downloadProvider,
                        resolvedFile = mergedDownload,
                    )
                    source is HttpSource -> HttpPageLoader(chapter, source)
                    source is LocalSource -> source.getFormat(chapter.chapter).let { format ->
                        when (format) {
                            is Format.Directory -> DirectoryPageLoader(format.file)
                            is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                            is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                        }
                    }
                    else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
                }
            }
            // SY <--
            downloaded != null -> DownloadPageLoader(
                chapter,
                manga,
                source,
                downloadManager,
                downloadProvider,
                resolvedFile = downloaded,
            )
            source is LocalSource -> source.getFormat(chapter.chapter).let { format ->
                when (format) {
                    is Format.Directory -> DirectoryPageLoader(format.file)
                    is Format.Archive -> ArchivePageLoader(format.file.archiveReader(context))
                    is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                }
            }
            source is HttpSource -> HttpPageLoader(chapter, source)
            source is StubSource -> error(context.stringResource(MR.strings.source_not_installed, source.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }
}
