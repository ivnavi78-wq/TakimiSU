package tachiyomi.domain.track.service

import tachiyomi.domain.track.model.Track

/** Conservative local binding checks. Never choose a remote account entry on the user's behalf. */
object TrackMigrationPolicy {
    fun hasBindingConflict(source: Track, destination: Track): Boolean {
        if (source.trackerId != destination.trackerId) return false
        val sameRemote = if (source.remoteId > 0L && destination.remoteId > 0L) {
            source.remoteId == destination.remoteId
        } else {
            source.remoteId == destination.remoteId &&
                source.remoteUrl.isNotBlank() && source.remoteUrl == destination.remoteUrl
        }
        return !sameRemote || (source.libraryId != null && source.libraryId != destination.libraryId)
    }

    fun canRetainDestination(source: Track, destination: Track): Boolean =
        source.trackerId == destination.trackerId && !hasBindingConflict(source, destination) &&
            source.lastChapterRead.isFinite() && destination.lastChapterRead.isFinite() &&
            destination.lastChapterRead >= source.lastChapterRead

    fun isPreparedFor(track: Track, source: Track, destinationMangaId: Long): Boolean =
        track.trackerId == source.trackerId && track.mangaId == destinationMangaId
}
