package tachiyomi.domain.track.service

import org.junit.jupiter.api.Test
import tachiyomi.domain.track.model.Track

class TrackMigrationPolicyTest {
    private val source = Track(
        id = 1, mangaId = 10, trackerId = 2, remoteId = 30, libraryId = 40,
        title = "Fixture", lastChapterRead = 8.0, totalChapters = 20, status = 1,
        score = 0.0, remoteUrl = "/fixture", startDate = 0, finishDate = 0, private = false,
    )
    private val destination = source.copy(id = 2, mangaId = 11)

    @Test
    fun `different remote bindings are rejected even on same tracker`() {
        check(TrackMigrationPolicy.hasBindingConflict(source, destination.copy(remoteId = 31)))
        check(TrackMigrationPolicy.hasBindingConflict(source, destination.copy(libraryId = 41)))
        check(TrackMigrationPolicy.hasBindingConflict(source, destination.copy(libraryId = null)))
    }

    @Test
    fun `unknown remote identities require matching nonempty url`() {
        val unknown = source.copy(remoteId = 0)
        check(!TrackMigrationPolicy.hasBindingConflict(unknown, unknown.copy(mangaId = 11)))
        check(TrackMigrationPolicy.hasBindingConflict(unknown, unknown.copy(remoteUrl = "/other")))
        check(TrackMigrationPolicy.hasBindingConflict(unknown.copy(remoteUrl = ""), unknown.copy(remoteUrl = "")))
    }

    @Test
    fun `retained tracker must preserve progress without guessing remote updates`() {
        check(TrackMigrationPolicy.canRetainDestination(source, destination))
        check(TrackMigrationPolicy.canRetainDestination(source, destination.copy(lastChapterRead = 9.0)))
        check(!TrackMigrationPolicy.canRetainDestination(source, destination.copy(lastChapterRead = 7.0)))
        check(!TrackMigrationPolicy.canRetainDestination(source, destination.copy(lastChapterRead = Double.NaN)))
    }

    @Test
    fun `enhanced tracker result must belong to requested service and destination`() {
        check(TrackMigrationPolicy.isPreparedFor(destination.copy(remoteId = 42), source, 11))
        check(!TrackMigrationPolicy.isPreparedFor(destination.copy(trackerId = 3), source, 11))
        check(!TrackMigrationPolicy.isPreparedFor(source, source, 11))
    }
}
