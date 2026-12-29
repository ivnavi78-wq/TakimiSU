package tachiyomi.data.track

import kotlinx.coroutines.flow.Flow
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.track.model.Track
import tachiyomi.domain.track.repository.TrackRepository

class TrackRepositoryImpl(
    private val handler: DatabaseHandler,
) : TrackRepository {

    override suspend fun getTrackById(id: Long): Track? {
        return handler.awaitOneOrNull { manga_syncQueries.getTrackById(id, TrackMapper::mapTrack) }
    }

    // SY -->
    override suspend fun getTracks(): List<Track> {
        return handler.awaitList {
            manga_syncQueries.getTracks(TrackMapper::mapTrack)
        }
    }

    override suspend fun getTracksByMangaIds(mangaIds: List<Long>): List<Track> {
        // KMK -->
        if (mangaIds.isEmpty()) return emptyList()
        return handler.await(inTransaction = true) {
            mangaIds.distinct().chunked(500).flatMap { ids ->
                manga_syncQueries.getTracksByMangaIds(ids, TrackMapper::mapTrack).executeAsList()
            }
        }
        // KMK <--
    }
    // SY <--

    override suspend fun getTracksByMangaId(mangaId: Long): List<Track> {
        return handler.awaitList {
            manga_syncQueries.getTracksByMangaId(mangaId, TrackMapper::mapTrack)
        }
    }

    override fun getTracksAsFlow(): Flow<List<Track>> {
        return handler.subscribeToList {
            manga_syncQueries.getTracks(TrackMapper::mapTrack)
        }
    }

    override fun getTracksByMangaIdAsFlow(mangaId: Long): Flow<List<Track>> {
        return handler.subscribeToList {
            manga_syncQueries.getTracksByMangaId(mangaId, TrackMapper::mapTrack)
        }
    }

    // KMK -->
    override suspend fun delete(mangaId: Long, trackerId: Long) {
        handler.await(inTransaction = true) {
            recordBindingChange(mangaId, trackerId, null)
            manga_syncQueries.delete(
                mangaId = mangaId,
                syncId = trackerId,
            )
        }
    }
    // KMK <--

    override suspend fun insert(track: Track) {
        insertValues(listOf(track))
    }

    override suspend fun insertAll(tracks: List<Track>) {
        insertValues(tracks)
    }

    // KMK -->
    private suspend fun insertValues(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        handler.await(inTransaction = true) {
            tracks.forEach { track ->
                recordBindingChange(track.mangaId, track.trackerId, track.remoteId)
                insertTrackRow(track)
            }
        }
    }

    private fun Database.recordBindingChange(mangaId: Long, syncId: Long, target: Long?) {
        // Look at the actual binding: legacy rows have no revision, and progress updates replace the row.
        val previous = sync_linksQueries.getCurrentTrackBinding(mangaId, syncId).executeAsOneOrNull()
        if (previous == target) return
        // Release the old slot first. A later relink only supersedes its own removal.
        if (previous != null && previous != 0L) {
            sync_linksQueries.advanceTrackLink(mangaId, syncId, previous, true)
        }
        if (target != null && target != 0L) {
            sync_linksQueries.advanceTrackLink(mangaId, syncId, target, false)
        }
    }
    // KMK <--
}

// KMK -->
/** Restore supplies its own revision in the same transaction as this write. */
fun Database.insertTrackRow(track: Track) {
    manga_syncQueries.insert(
        mangaId = track.mangaId,
        syncId = track.trackerId,
        remoteId = track.remoteId,
        libraryId = track.libraryId,
        title = track.title,
        lastChapterRead = track.lastChapterRead,
        totalChapters = track.totalChapters,
        status = track.status,
        score = track.score,
        remoteUrl = track.remoteUrl,
        startDate = track.startDate,
        finishDate = track.finishDate,
        private = track.private,
    )
}
// KMK <--
