package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupFlatMetadata
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.backupChapterMapper
import eu.kanade.tachiyomi.data.backup.models.backupMergedMangaReferenceMapper
import eu.kanade.tachiyomi.data.backup.models.backupTrackMapper
import eu.kanade.tachiyomi.source.online.MetadataSource
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import exh.source.MERGED_SOURCE_ID
import exh.source.getMainSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFlatMetadataById
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaBackupCreator(
    private val handler: DatabaseHandler = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val getHistory: GetHistory = Injekt.get(),
    // SY -->
    private val sourceManager: SourceManager = Injekt.get(),
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
    private val getFlatMetadataById: GetFlatMetadataById = Injekt.get(),
    // SY <--
) {

    suspend operator fun invoke(mangas: List<Manga>, options: BackupOptions): List<BackupManga> {
        return mangas.distinctBy { it.id }.map {
            currentCoroutineContext().ensureActive()
            backupManga(it, options)
        }
    }

    private suspend fun backupManga(selected: Manga, options: BackupOptions): BackupManga {
        // Custom edits live outside SQLite; do not claim atomicity across the two stores.
        val customInfo = if (options.customInfo) getCustomMangaInfo.getStrict(selected.id) else null
        val source = sourceManager.get(selected.source)?.getMainSource<MetadataSource<*, *>>()
        return handler.await(inTransaction = true) {
            currentCoroutineContext().ensureActive()
            val manga = checkNotNull(mangasQueries.getMangaById(selected.id, MangaMapper::mapManga).executeAsOneOrNull()) {
                "Selected backup entry no longer exists"
            }
            check(manga.source == selected.source && manga.url == selected.url) {
                "Selected backup entry changed identity"
            }
            val mangaObject = manga.toBackupManga(customInfo)

            // SY -->
            if (manga.source == MERGED_SOURCE_ID) {
                mangaObject.mergedMangaReferences = handler.awaitList {
                    mergedQueries.selectByMergeId(manga.id, backupMergedMangaReferenceMapper)
                }
            }

            if (source != null) {
                getFlatMetadataById.await(manga.id)?.let { flatMetadata ->
                    mangaObject.flatMetadata = BackupFlatMetadata.copyFrom(flatMetadata)
                }
            }
            // SY <--

            mangaObject.excludedScanlators = handler.awaitList {
                excluded_scanlatorsQueries.getExcludedScanlatorsByMangaId(manga.id)
            }

            if (options.chapters) {
                // Backup all the chapters
                handler.awaitList {
                    chaptersQueries.getChaptersByMangaId(
                        mangaId = manga.id,
                        applyFilter = 0, // false
                        // KMK -->
                        Manga.CHAPTER_SHOW_NOT_BOOKMARKED,
                        Manga.CHAPTER_SHOW_BOOKMARKED,
                        // KMK <--
                        mapper = backupChapterMapper,
                    )
                }
                    .takeUnless(List<BackupChapter>::isEmpty)
                    ?.let { mangaObject.chapters = it }
            }

            if (options.categories) {
                // Backup categories for this manga
                val categoriesForManga = getCategories.await(manga.id)
                if (categoriesForManga.isNotEmpty()) {
                    mangaObject.categories = categoriesForManga.filterNot { it.isSystemCategory }.map { it.order }
                }
            }

            if (options.tracking) {
                val tracks = handler.awaitList { manga_syncQueries.getTracksByMangaId(manga.id, backupTrackMapper) }
                if (tracks.isNotEmpty()) {
                    mangaObject.tracking = tracks
                }
            }

            if (options.history) {
                mangaObject.history = run {
                    val sessions = historyQueries.getReadingSessions(listOf(manga.id)).executeAsList().groupBy { it.chapter_id }
                    historyQueries.getBackupHistoryByMangaId(manga.id).executeAsList().map { history ->
                        BackupHistory(
                            url = history.url,
                            lastRead = history.last_read?.time ?: 0L,
                            readDuration = history.time_read,
                            readingSessions = sessions[history.chapter_id].orEmpty().map {
                                BackupReadingSession(it.session_id, it.ended_at_millis, it.duration_millis)
                            },
                        )
                    }
                }
            }

            currentCoroutineContext().ensureActive()
            mangaObject
        }
    }
}

private fun Manga.toBackupManga(/* SY --> */customMangaInfo: CustomMangaInfo?/* SY <-- */) =
    BackupManga(
        url = this.url,
        // SY -->
        title = this.ogTitle,
        artist = this.ogArtist,
        author = this.ogAuthor,
        description = this.ogDescription,
        genre = this.ogGenre.orEmpty(),
        status = this.ogStatus.toInt(),
        thumbnailUrl = this.ogThumbnailUrl,
        // SY <--
        favorite = this.favorite,
        source = this.source,
        dateAdded = this.dateAdded,
        viewer = (this.viewerFlags.toInt() and ReadingMode.MASK),
        viewer_flags = this.viewerFlags.toInt(),
        chapterFlags = this.chapterFlags.toInt(),
        updateStrategy = this.updateStrategy,
        lastModifiedAt = this.lastModifiedAt,
        favoriteModifiedAt = this.favoriteModifiedAt,
        version = this.version,
        notes = this.notes,
        initialized = this.initialized,
        memo = MemoColumnAdapter.encode(this.memo),
        // SY -->
    ).also { backupManga ->
        customMangaInfo?.let {
            backupManga.customTitle = it.title
            backupManga.customArtist = it.artist
            backupManga.customAuthor = it.author
            backupManga.customThumbnailUrl = it.thumbnailUrl
            backupManga.customDescription = it.description
            backupManga.customGenre = it.genre
            backupManga.customStatus = it.status?.toInt() ?: 0
        }
    }
// SY <--
