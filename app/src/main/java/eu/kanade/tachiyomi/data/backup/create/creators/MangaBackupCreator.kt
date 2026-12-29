package eu.kanade.tachiyomi.data.backup.create.creators

import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.historyResetTimes
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupFlatMetadata
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupHistoryChapterIdentity
import eu.kanade.tachiyomi.data.backup.models.BackupLinkPolicy
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.backupChapterMapper
import eu.kanade.tachiyomi.data.backup.models.backupMergedMangaReferenceMapper
import eu.kanade.tachiyomi.data.backup.models.backupTrackMapper
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchMetadata
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTag
import eu.kanade.tachiyomi.data.backup.models.metadata.BackupSearchTitle
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import exh.source.MERGED_SOURCE_ID
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.MemoColumnAdapter
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MangaBackupCreator(
    private val handler: DatabaseHandler = Injekt.get(),
    // SY -->
    private val getCustomMangaInfo: GetCustomMangaInfo = Injekt.get(),
    // SY <--
) {

    // KMK -->
    suspend operator fun invoke(mangas: List<Manga>, options: BackupOptions, forSync: Boolean = false): List<BackupManga> = buildList {
        forEachBatch(mangas, options, forSync) { addAll(it) }
    }
    // KMK <--

    internal suspend fun forEachBatch(
        mangas: List<Manga>,
        options: BackupOptions,
        // KMK -->
        forSync: Boolean = false,
        // KMK <--
        consume: suspend (List<BackupManga>) -> Unit,
    ) {
        for (batch in mangas.asSequence().distinctBy { it.id }.chunked(32)) {
            currentCoroutineContext().ensureActive()
            // Custom edits live outside SQLite; do not claim atomicity across the two stores.
            val customInfo = if (options.customInfo) {
                // KMK -->
                batch.associate { it.id to getCustomMangaInfo.getRevisionStrict(it.id) }
                // KMK <--
            } else {
                emptyMap()
            }
            val entries = handler.await(inTransaction = true) {
                val ids = batch.map { it.id }
                val owners = mangasQueries.getBackupMangasByIds(ids, MangaMapper::mapManga).executeAsList().associateBy { it.id }
                val excludedScanlators = excluded_scanlatorsQueries.getBackupExcludedScanlatorsByMangaIds(ids).executeAsList()
                    .groupBy({ it.manga_id }, { it.scanlator })
                val chapters = if (options.chapters) {
                    // KMK -->
                    chaptersQueries.getBackupChaptersByMangaIds(ids) { id, mangaId, url, name, scanlator, read, bookmark, lastPageRead, chapterNumber, sourceOrder, dateFetch, dateUpload, lastModifiedAt, version, isSyncing, memo, bookmarkVersion ->
                        mangaId to backupChapterMapper(
                            id, mangaId, url, name, scanlator, read, bookmark, lastPageRead, chapterNumber,
                            sourceOrder, dateFetch, dateUpload, lastModifiedAt, version, isSyncing, memo, bookmarkVersion,
                        )
                        // KMK <--
                    }.executeAsList().groupBy({ it.first }, { it.second })
                } else {
                    emptyMap()
                }
                val tracks = if (options.tracking) {
                    manga_syncQueries.getTracksByMangaIds(ids) { id, mangaId, syncId, mediaId, libraryId, title, lastChapterRead, totalChapters, status, score, remoteUrl, startDate, finishDate, isPrivate ->
                        mangaId to backupTrackMapper(
                            id, mangaId, syncId, mediaId, libraryId, title, lastChapterRead, totalChapters,
                            status, score, remoteUrl, startDate, finishDate, isPrivate,
                        )
                    }.executeAsList().groupBy({ it.first }, { it.second })
                } else {
                    emptyMap()
                }
                val categories = if (options.categories) {
                    categoriesQueries.getBackupCategoryOrdersByMangaIds(ids).executeAsList()
                        .groupBy({ it.manga_id }, { it.category_order })
                } else {
                    emptyMap()
                }
                // KMK --> Read edits in the same transaction and batches as the active rows.
                val categoryLinks = if (options.categories) {
                    sync_linksQueries.getBackupCategoryLinks(ids).executeAsList().groupBy({ it.manga_id }) {
                        BackupCategoryLink(it.category_order, it.revision, it.removed)
                    }
                } else {
                    emptyMap()
                }
                val trackLinks = if (options.tracking) {
                    sync_linksQueries.getTrackLinks(ids).executeAsList().groupBy({ it.manga_id }) {
                        BackupTrackLink(it.sync_id, it.remote_id, it.revision, it.removed)
                    }
                } else {
                    emptyMap()
                }
                // KMK <--
                val history = if (options.history) {
                    val sessions = historyQueries.getSyncSessionsByMangaIds(ids).executeAsList().groupBy { it.chapter_id }
                    // KMK --> Never advertise a local clear as an event for another device.
                    val rows = historyQueries.getBackupHistoryByMangaIds(ids).executeAsList()
                    val omitted = if (forSync) {
                        historyResetTimes(
                            rows.filter { it.last_read?.time == 0L && sessions[it.chapter_id].isNullOrEmpty() }.map { it.chapter_id },
                        )
                    } else {
                        emptyMap()
                    }
                    rows.asSequence().filterNot { it.chapter_id in omitted }
                        .groupBy({ it.manga_id }) { row ->
                            // KMK <--
                            BackupHistory(
                                url = row.url,
                                lastRead = row.last_read?.time ?: 0L,
                                readDuration = row.time_read,
                                chapterIdentity = if (row.duplicate_url != 0L) {
                                    BackupHistoryChapterIdentity(row.name, row.scanlator, row.chapter_number.toFloat(), row.date_fetch, row.date_upload, row.source_order)
                                } else {
                                    null
                                },
                                readingSessions = sessions[row.chapter_id].orEmpty().map {
                                    BackupReadingSession(it.session_id, it.ended_at_millis, it.duration_millis)
                                },
                            )
                        }
                } else {
                    emptyMap()
                }
                // KMK -->
                val mergeIds = owners.values.filter { it.source == MERGED_SOURCE_ID }.map { it.id }
                val references = if (mergeIds.isEmpty()) {
                    emptyMap()
                } else {
                    mergedQueries.getBackupReferencesByMergeIds(mergeIds, backupMergedMangaReferenceMapper)
                        .executeAsList().groupBy({ it.first }, { it.second })
                }
                val metadata = backupFlatMetadata(ids)
                // KMK <--
                batch.map { selected ->
                    currentCoroutineContext().ensureActive()
                    val manga = checkNotNull(owners[selected.id]) {
                        "Selected backup entry no longer exists"
                    }
                    check(manga.source == selected.source && manga.url == selected.url) {
                        "Selected backup entry changed identity"
                    }
                    // KMK -->
                    manga.toBackupManga(customInfo[manga.id]).apply {
                        mergedMangaReferences = references[manga.id].orEmpty()
                        flatMetadata = metadata[manga.id]
                        // KMK <--
                        this.history = history[manga.id].orEmpty()
                        this.chapters = chapters[manga.id].orEmpty()
                        this.tracking = tracks[manga.id].orEmpty()
                        this.categories = categories[manga.id].orEmpty()
                        // KMK -->
                        this.categoryLinks = categoryLinks[manga.id].orEmpty()
                        this.trackLinks = trackLinks[manga.id].orEmpty()
                        check(BackupLinkPolicy.validTracks(this)) { "Tracker binding changed during backup" }
                        // KMK <--
                        this.excludedScanlators = excludedScanlators[manga.id].orEmpty()
                    }
                }
            }
            currentCoroutineContext().ensureActive()
            consume(entries)
        }
    }

    // KMK -->
    private fun Database.backupFlatMetadata(ids: List<Long>): Map<Long, BackupFlatMetadata> {
        if (ids.isEmpty()) return emptyMap()
        val metadata = search_metadataQueries.getBackupMetadataByMangaIds(ids) { owner, uploader, extra, indexed, version ->
            owner to BackupSearchMetadata(uploader, extra, indexed, version.toInt())
        }.executeAsList().toMap()
        if (metadata.isEmpty()) return emptyMap()
        val tags = search_tagsQueries.getBackupTagsByMangaIds(metadata.keys) { owner, namespace, name, type ->
            owner to BackupSearchTag(namespace, name, type.toInt())
        }.executeAsList().groupBy({ it.first }, { it.second })
        val titles = search_titlesQueries.getBackupTitlesByMangaIds(metadata.keys) { owner, title, type ->
            owner to BackupSearchTitle(title, type.toInt())
        }.executeAsList().groupBy({ it.first }, { it.second })
        return metadata.mapValues { (owner, record) ->
            BackupFlatMetadata(record, tags[owner].orEmpty(), titles[owner].orEmpty())
        }
    }
    // KMK <--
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
            // KMK -->
            backupManga.customModifiedAt = it.modifiedAtMillis
            backupManga.customCleared = !it.hasEdits && it.modifiedAtMillis > 0L
            backupManga.customEmptyGenre = it.genre?.isEmpty() == true
            // KMK <--
        }
    }
// SY <--
