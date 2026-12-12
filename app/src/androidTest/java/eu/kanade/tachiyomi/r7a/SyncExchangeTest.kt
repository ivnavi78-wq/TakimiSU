package eu.kanade.tachiyomi.r7a

import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.SyncWorkPolicy
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URL
import java.util.concurrent.TimeUnit

// KMK -->
/** Fresh install per method. Only the runner's in-memory snapshot survives a profile change. */
class SyncExchangeTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sync = Injekt.get<SyncPreferences>()
    private val manager = SyncManager(context)
    private val db = Injekt.get<DatabaseHandler>()
    private val host = "http://127.0.0.1:18673"
    private val source = 7551234L

    private suspend fun owner(url: String = "/work") = Injekt.get<GetMangaByUrlAndSourceId>().await(url, source)

    private suspend fun configure() {
        check(owner() == null && !sync.getSyncSettings().readEntries)
        sync.setSyncSettings(
            sync.getSyncSettings().copy(
                appSettings = false,
                extensionStores = false,
                sourceSettings = false,
                tracking = false,
                customInfo = false,
                categories = false,
                savedSearchesFeeds = false,
            ),
        )
        sync.clientHost().set(host)
        sync.clientAPIKey().set("synthetic-sync-credential")
        sync.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
    }

    private suspend fun seed(time: Long?, version: Long, url: String = "/work", reset: Boolean = false) {
        val release = BackupChapter("/one", "Chapter 1", chapterNumber = 1f, bookmark = !reset, read = !reset, version = version)
        MangaRestorer(true).restore(
            BackupManga(
                source,
                url,
                "Exchange",
                favorite = time != null,
                favoriteModifiedAt = time,
                version = version,
                chapters = listOf(release),
            ),
            emptyList(),
        )
    }

    private suspend fun exchange() {
        val result = manager.syncData { }
        check(result.conflictTitles == 0 && result.deferredHistory == 0 && sync.lastSyncTimestamp().get() > 0)
    }

    @Test
    fun sendFirstSnapshot() = runBlocking(Dispatchers.IO) {
        configure()
        seed(100, 3)
        seed(null, 2, "/excluded-entry")
        check(owner("/excluded-entry")?.favorite == false)
        exchange()
        val stamp = sync.lastSyncTimestamp().get()
        sync.clientHost().set("$host/conflict")
        check(runCatching { manager.syncData() }.isFailure)
        check(sync.lastSyncTimestamp().get() == stamp)
        var switched = false
        sync.clientHost().set(host)
        check(
            runCatching {
                manager.syncData { stage ->
                    if (stage == SyncStage.PRE_UPLOAD_CHECK) {
                        sync.clientHost().set("$host/changed")
                        sync.clientHost().set(host)
                        switched = true
                    }
                }
            }.isFailure && switched,
        )
        check(sync.lastSyncTimestamp().get() == stamp)
    }

    @Test
    fun removeFromSecondProfile() = runBlocking(Dispatchers.IO) {
        configure()
        exchange()
        val first = checkNotNull(owner())
        check(first.favorite && first.favoriteModifiedAt == 100L && owner("/excluded-entry") == null)
        check(Injekt.get<GetChaptersByMangaId>().awaitStrict(first.id).single().bookmark)
        seed(100, 9, reset = true)
        val local = checkNotNull(owner())
        db.await(true) {
            applyRemoteRemoval(local, local, BackupManga(source, "/work", "Exchange", favorite = false, favoriteModifiedAt = 200))
        }
        seed(null, 2, "/selected-entry")
        sync.setSyncSettings(sync.getSyncSettings().copy(readEntries = true))
        val stamp = sync.lastSyncTimestamp().get()
        sync.clientHost().set("$host/lost")
        check(runCatching { manager.syncData() }.isFailure)
        check(sync.lastSyncTimestamp().get() == stamp)
        sync.clientHost().set(host)
        exchange()
        check(owner()?.favorite == false)
    }

    @Test
    fun replayAndReAdd() = runBlocking(Dispatchers.IO) {
        configure()
        seed(100, 3)
        exchange()
        check(owner()?.favorite == false && owner()?.favoriteModifiedAt == 200L)
        check(owner("/selected-entry") == null)
        sync.setSyncSettings(sync.getSyncSettings().copy(readEntries = true))
        exchange()
        check(owner("/selected-entry")?.favorite == false)
        seed(300, 12, reset = true)
        exchange()
        check(owner()?.favorite == true && owner()?.favoriteModifiedAt == 300L)
    }

    @Test
    fun confirmAndCancelPeriodic() = runBlocking(Dispatchers.IO) {
        configure()
        seed(100, 3)
        exchange()
        val current = checkNotNull(owner())
        check(current.favorite && current.favoriteModifiedAt == 300L)
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(current.id).single()
        check(!chapter.read && !chapter.bookmark)
        sync.clientHost().set("$host/hold")
        sync.syncInterval().set(1440)
        val periodic = PeriodicWorkRequestBuilder<SyncDataJob>(24, TimeUnit.HOURS)
            .addTag(SyncWorkPolicy.TAG_JOB).addTag(SyncWorkPolicy.TAG_AUTO).build()
        val work = context.workManager
        val name = SyncWorkPolicy.TAG_AUTO
        work.enqueueUniquePeriodicWork(name, ExistingPeriodicWorkPolicy.UPDATE, periodic).result.await()
        withTimeout(30000) {
            while (URL("$host/waiting").readText() != "yes") delay(100)
        }
        check(work.getWorkInfoById(periodic.id).await()?.state == WorkInfo.State.RUNNING)
        SyncDataJob.stop(context)
        withTimeout(15000) {
            while (work.getWorkInfoById(periodic.id).await()?.let { it.state != WorkInfo.State.CANCELLED } == true ||
                work.getWorkInfosForUniqueWork(name).await().none { it.id != periodic.id && it.state == WorkInfo.State.ENQUEUED }
            ) {
                delay(100)
            }
        }
        check(work.getWorkInfosForUniqueWork(name).await().count { !it.state.isFinished } == 1)
        sync.syncService().set(SyncManager.SyncService.NONE.value)
        SyncDataJob.setupTask(context)
    }
}
// KMK <--
