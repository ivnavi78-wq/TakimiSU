package eu.kanade.domain.manga.interactor

import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import java.time.Instant
import java.time.ZonedDateTime

class UpdateManga(
    private val mangaRepository: MangaRepository,
    private val fetchInterval: FetchInterval,
) {

    suspend fun await(mangaUpdate: MangaUpdate): Boolean {
        return mangaRepository.update(mangaUpdate)
    }

    suspend fun awaitAll(mangaUpdates: List<MangaUpdate>): Boolean {
        return mangaRepository.updateAll(mangaUpdates)
    }

    suspend fun awaitUpdateFetchInterval(
        manga: Manga,
        dateTime: ZonedDateTime = ZonedDateTime.now(),
        window: Pair<Long, Long> = fetchInterval.getWindow(dateTime),
        // KMK -->
        latestRelease: Long? = null,
        // KMK <--
    ): Boolean {
        val live = mangaRepository.getMangaByIdOrNull(manga.id) ?: return false
        if (live.source != manga.source || live.url != manga.url ||
            live.fetchInterval != manga.fetchInterval || live.nextUpdate != manga.nextUpdate
        ) {
            return false
        }
        // KMK -->
        return saveSchedule(live, live, dateTime, window, latestRelease)
        // KMK <--
    }

    /** Manual changes are explicit and must recalculate the next date immediately. */
    suspend fun awaitSetFetchInterval(manga: Manga, interval: Int): Boolean {
        require(interval >= 0)
        val live = mangaRepository.getMangaByIdOrNull(manga.id) ?: return false
        if (live.source != manga.source || live.url != manga.url ||
            live.fetchInterval != manga.fetchInterval || live.nextUpdate != manga.nextUpdate
        ) {
            return false
        }
        val now = ZonedDateTime.now()
        return saveSchedule(live, live.copy(fetchInterval = -interval, nextUpdate = 0L), now, fetchInterval.getWindow(now))
    }

    private suspend fun saveSchedule(
        expected: Manga,
        calculationInput: Manga,
        dateTime: ZonedDateTime,
        window: Pair<Long, Long>,
        // KMK -->
        latestRelease: Long? = null,
        // KMK <--
    ): Boolean {
        // KMK -->
        val update = fetchInterval.toMangaUpdate(calculationInput, dateTime, window, latestRelease)
        // KMK <--
        return mangaRepository.updateFetchScheduleIfUnchanged(
            expected,
            checkNotNull(update.fetchInterval),
            checkNotNull(update.nextUpdate),
        )
    }

    suspend fun awaitUpdateLastUpdate(mangaId: Long): Boolean {
        return mangaRepository.update(MangaUpdate(id = mangaId, lastUpdate = Instant.now().toEpochMilli()))
    }

    suspend fun awaitUpdateCoverLastModified(mangaId: Long): Boolean {
        return mangaRepository.update(MangaUpdate(id = mangaId, coverLastModified = Instant.now().toEpochMilli()))
    }

    suspend fun awaitUpdateFavorite(mangaId: Long, favorite: Boolean): Boolean {
        val dateAdded = when (favorite) {
            true -> Instant.now().toEpochMilli()
            false -> 0
        }
        return mangaRepository.update(
            MangaUpdate(id = mangaId, favorite = favorite, dateAdded = dateAdded),
        )
    }
}
