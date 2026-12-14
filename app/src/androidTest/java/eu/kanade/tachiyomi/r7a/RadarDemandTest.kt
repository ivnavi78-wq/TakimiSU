package eu.kanade.tachiyomi.r7a

import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.manga.RadarReviewReason
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
class RadarDemandTest {
    private class Donor : HttpSource() {
        override val name = "Offline catalogue"
        override val lang = "en"
        override val baseUrl = "https://fixture.invalid"
        override val supportsLatest = false
        val requests = AtomicInteger()

        @Volatile
        var entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()

        @Volatile
        var hold = false

        @Volatile
        var volumeChapters: List<Int>? = null

        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
            requests.incrementAndGet()
            return MangasPage(
                listOf(
                    SManga.create().apply {
                        url = "/candidate"
                        title = "Emperor of Solo Play"
                    },
                ),
                false,
            )
        }

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            requests.incrementAndGet()
            if (hold && fetchChapters) {
                entered.complete(Unit)
                resume.await()
            }
            val volume = volumeChapters
            val rows = (volume ?: (1..4).toList()).map { i ->
                SChapter.create().apply {
                    name = if (volume != null) "Том 1 Глава $i" else "Chapter $i"
                    chapter_number = i.toFloat()
                    url = "/candidate/$i"
                }
            }
            return SMangaUpdate(manga, if (fetchChapters) rows else chapters)
        }
    }

    @Test
    fun demandAndInvalidation() = runBlocking {
        val manager = Injekt.get<SourceManager>()
        withTimeout(30000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val before = registry.value
        val donor = Donor()
        val prefs = Injekt.get<PreferenceStore>()
        val radar = SourceRadar(prefs, Injekt.get(), manager)
        SourceRadar.initCacheDir(InstrumentationRegistry.getInstrumentation().targetContext)
        prefs.getBoolean(SourceRadar.NOTIFY_BATCH_PREF_KEY, true).set(false)
        prefs.getBoolean(SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY, false).set(true)
        suspend fun seed(url: String, numbers: List<Int>, complete: Boolean = false, read: Boolean = complete): tachiyomi.domain.manga.model.Manga {
            val row = BackupManga(
                12,
                url,
                "The King of Soloplay",
                description = "Alternative titles: Emperor of Solo Play",
                chapters = numbers.map { i -> BackupChapter("/$i", "Chapter $i", read = read, chapterNumber = i.toFloat()) },
                status = if (complete) SManga.COMPLETED else SManga.ONGOING,
                initialized = true,
            )
            MangaRestorer().restore(row, emptyList())
            return checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, 12))
        }
        try {
            registry.value = mapOf(donor.id to donor)
            val finished = seed("/complete", listOf(1, 2), true)
            val backlog = seed("/backlog", listOf(1, 2, 3))
            val gap = seed("/gap", listOf(1, 3))
            check(radar.scanIfNeeded(finished) == null && radar.scanIfNeeded(backlog) == null)
            check(donor.requests.get() == 0)
            val hit = checkNotNull(radar.scanIfNeeded(gap))
            check(hit.coveredMissingChapters == listOf(2) && hit.aheadBy == 1)
            val calls = donor.requests.get()
            check(calls == 3 && radar.scanIfNeeded(gap) == hit)
            check(SourceRadar.startBatchScan(automatic = true))
            val end = withTimeout(30000) {
                SourceRadar.batchState.first { !it.isRunning && it.processed == 3 }
            }
            check(end.foundAhead == 1 && donor.requests.get() == calls)
            check(radar.scanIfNeeded(backlog, force = true)?.aheadBy == 1)
            check(donor.requests.get() > calls)
            val ready = seed("/last-unread", listOf(1))
            val start = donor.requests.get()
            val follower = async { radar.scanIfNeeded(ready) }
            val first = checkNotNull(radar.scanIfNeeded(ready))
            check(follower.await() == first && first.aheadBy == 3)
            check(donor.requests.get() == start + 3)
            val tail = seed("/tail", listOf(252, 253), read = true)
            donor.volumeChapters = (252..257).toList()
            val confirmed = checkNotNull(radar.scanIfNeeded(tail, force = true))
            check(confirmed.aheadBy == 4 && confirmed.continuationEnd == 257.0)
            check(SourceRadar.aheadMap.value[tail.id] == 4)
            donor.volumeChapters = listOf(252, 253, 255, 256, 257)
            val uncertain = checkNotNull(radar.scanWithDetails(tail, force = true))
            check(uncertain.match == null && uncertain.review?.reason == RadarReviewReason.MISSING_NEXT)
            check(uncertain.review?.candidate?.remoteUrl == "/candidate")
            check(tail.id !in SourceRadar.matchMap.value && tail.id !in SourceRadar.aheadMap.value)
            val requests = donor.requests.get()
            val cached = checkNotNull(radar.scanWithDetails(tail))
            check(cached.cached && cached.review == uncertain.review && donor.requests.get() == requests)
            donor.volumeChapters = null
            SourceRadar.clearCacheForManga(ready.id)
            donor.hold = true
            withTimeout(30000) {
                val cancelled = async { radar.scanIfNeeded(ready, force = true) }
                donor.entered.await()
                cancelled.cancelAndJoin()
                check(ready.id !in SourceRadar.matchMap.value)
            }
            donor.entered = CompletableDeferred()
            withTimeout(30000) {
                val delayed = async { radar.scanIfNeeded(gap, force = true) }
                donor.entered.await()
                SourceRadar.clearCacheForManga(gap.id)
                donor.resume.complete(Unit)
                check(delayed.await() == null && gap.id !in SourceRadar.matchMap.value)
            }
            SourceRadar.ignoreManga(backlog.id)
            SourceRadar.ignoreSource(donor.id)
            check(radar.isMangaIgnored(backlog.id) && SourceRadar.matchMap.value.isEmpty())
        } finally {
            donor.resume.complete(Unit)
            SourceRadar.stopBatchScan()
            registry.value = before
        }
    }
}
// KMK <--
