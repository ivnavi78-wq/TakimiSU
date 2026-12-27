package eu.kanade.tachiyomi.r7a

import android.app.ActivityOptions
import android.app.Notification
import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.library.LibraryDiagnosticEvidence
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateLiveProgress
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.r7a.FixtureUi.tap
import eu.kanade.tachiyomi.r7a.FixtureUi.visible
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.FrozenMangaRecord
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.PortableSnapshotPolicy
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.notificationManager
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.InsertLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.InsertLibraryUpdateErrorMessages
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.FetchInterval
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPOutputStream

// KMK -->
/** Real restore, selection, WorkManager, catalogue calls and chapter reconciliation on a disposable emulator. */
class LibraryWorkloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = Injekt.get<PreferenceStore>()
    private val full = InstrumentationRegistry.getArguments().getString("fullQueue") == "true"
    private val scale = full && InstrumentationRegistry.getArguments().getString("scaleLibrary") == "true"
    // Only aggregate queue sizes, no account, source or title identifiers.
    private val sizes = if (full) {
        listOf(880, 404, 212, 120, 61, 36, 31, 21, 11, 7, 3, 3, 3, 2, 2, 2, 2, 2, 1, 1, 1)
    } else {
        listOf(40, 20, 12, 8)
    }
    private val sources = sizes.indices.map { index ->
        DelayedSource(index, if (scale) sizes.take(index).sum() else null)
    }

    private enum class Scenario { TIMED, PERIODIC, HOLD, HEALTHY, AUTH, AUTH_AGAIN, TIMEOUT, BLOCKING_TIMEOUT, OFFLINE, REMOVED, REPLACED_ERROR, FULL }

    // One owner per row, ordered by source then by its local ordinal. Keep only the current
    // title's chapter list in memory. The initial archive still goes through BackupRestoreJob.
    private object ScaledLibrary {
        const val FIRST_UPLOAD = 1_700_000_000_000L
        private val db = Injekt.get<DatabaseHandler>()
        private val driver = Injekt.get<SqlDriver>()

        private fun prefix(i: Long) = 448_195L * i * i / (1805L * 1805L)
        fun size(index: Int) = 1 + (prefix(index + 1L) - prefix(index.toLong())).toInt()
        fun status(index: Int) = when (index % 3) {
            0 -> SManga.ONGOING
            1 -> SManga.COMPLETED
            else -> SManga.ON_HIATUS
        }

        private fun execute(sql: String) {
            driver.execute(null, sql, 0).value
        }

        private fun scalar(sql: String) = driver.executeQuery(null, sql, { rows ->
            check(rows.next().value)
            QueryResult.Value(checkNotNull(rows.getLong(0)))
        }, 0).value

        suspend fun seed(ids: List<Long>) = db.await(true) {
            assertEquals(1805L, scalar("SELECT count(*) FROM chapters"))
            execute("CREATE TABLE queue_shape(id INTEGER PRIMARY KEY, chapters INTEGER NOT NULL, status INTEGER NOT NULL)")
            for (part in ids.indices.chunked(200)) {
                val values = part.joinToString { i -> "(${ids[i]},${size(i)},${status(i)})" }
                execute("INSERT INTO queue_shape VALUES $values")
            }
            // Chapter one came from the archive. Populate the other 448,195 on the SQLite side.
            execute(
                """
                INSERT INTO chapters(manga_id,url,name,read,bookmark,last_page_read,chapter_number,source_order,date_fetch,date_upload)
                WITH RECURSIVE seq(n) AS (
                    SELECT 2 UNION ALL SELECT n+1 FROM seq WHERE n < (SELECT max(chapters) FROM queue_shape)
                )
                SELECT q.id, m.url || '/' || n, 'Chapter ' || n, n%3 != 0, n%17 = 1, (n*7)%31, n, q.chapters-n, 0, 0
                FROM queue_shape q JOIN mangas m ON m._id=q.id JOIN seq ON n<=q.chapters
                """.trimIndent(),
            )
            execute(
                """
                INSERT INTO history(chapter_id,last_read,time_read)
                SELECT _id,1700100000000+_id,60000+_id FROM chapters WHERE chapter_number%17=1
                """.trimIndent(),
            )
            execute(
                """
                INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis)
                SELECT chapter_id,'queue-' || chapter_id,last_read,time_read FROM history
                """.trimIndent(),
            )
        }

        suspend fun verify(firstUpload: Long) = db.await(true) {
            assertEquals(450_000L, scalar("SELECT count(*) FROM chapters"))
            assertEquals(
                1805L,
                scalar(
                    """
                    SELECT count(*) FROM queue_shape q JOIN mangas m ON q.id=m._id
                    WHERE m.favorite=1 AND m.status=q.status AND m.initialized=1
                    AND (SELECT count(DISTINCT source_order) FROM chapters WHERE manga_id=q.id)=q.chapters
                    """.trimIndent(),
                ),
            )
            assertEquals(
                450_000L,
                scalar(
                    """
                    SELECT count(*) FROM chapters c JOIN queue_shape q ON q.id=c.manga_id JOIN mangas m ON m._id=q.id
                    WHERE c.source_order BETWEEN 0 AND q.chapters-1
                    AND c.chapter_number=q.chapters-c.source_order
                    AND c.url=m.url || '/' || (q.chapters-c.source_order)
                    AND c.read=(c.chapter_number%3 != 0) AND c.bookmark=(c.chapter_number%17=1)
                    AND c.last_page_read=(c.chapter_number*7)%31
                    AND c.date_upload=CASE WHEN c.chapter_number=1 THEN $firstUpload ELSE 0 END
                    """.trimIndent(),
                ),
            )
            val expected = (0 until 1805).sumOf { (size(it) + 16L) / 17 }
            assertEquals(expected, scalar("SELECT count(*) FROM history"))
            assertEquals(expected, scalar("SELECT count(*) FROM reading_sessions"))
            assertEquals(
                expected,
                scalar(
                    """
                    SELECT count(*) FROM history h JOIN chapters c ON c._id=h.chapter_id
                    JOIN reading_sessions r ON r.chapter_id=c._id
                    WHERE c.chapter_number%17=1 AND h.last_read=1700100000000+c._id AND h.time_read=60000+c._id
                    AND r.session_id='queue-' || c._id AND r.ended_at_millis=h.last_read AND r.duration_millis=h.time_read
                    """.trimIndent(),
                ),
            )
            expected
        }

        suspend fun cleanup() = db.await(true) { execute("DROP TABLE queue_shape") }
    }

    private class DelayedSource(val index: Int, private val firstIndex: Int?) : HttpSource() {
        override val name = "Queue fixture $index"
        override val lang = "en"
        override val baseUrl = "https://fixture.invalid"
        override val supportsLatest = false

        @Volatile
        var scenario = Scenario.TIMED

        @Volatile
        var blockedCallCancelled = false
        val resume = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finishRetry = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finishPeriodic = kotlinx.coroutines.CompletableDeferred<Unit>()
        val seen = ConcurrentHashMap.newKeySet<String>()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            check(fetchDetails == (scenario == Scenario.FULL) && fetchChapters)
            if (firstIndex == null) check(chapters.size == 1)
            if (!seen.add(manga.url)) check(scenario == Scenario.OFFLINE || scenario == Scenario.TIMEOUT)
            when (scenario) {
                Scenario.REMOVED -> resume.await()
                Scenario.REPLACED_ERROR -> finishRetry.await()
                Scenario.FULL -> {
                    // Scaled latencies to finish within the worker budget. Chapter and metadata requests are combined.
                    val ordinal = manga.url.substringAfterLast('/').toInt()
                    delay(
                        when (index) {
                            0 -> listOf(200L, 1350L, 300L, 1550L, 850L)[ordinal % 5]
                            5 -> 4000L
                            else -> 300L
                        },
                    )
                }
                Scenario.PERIODIC -> finishPeriodic.await()
                Scenario.HOLD -> kotlinx.coroutines.awaitCancellation()
                Scenario.OFFLINE -> throw java.net.UnknownHostException()
                Scenario.TIMEOUT -> delay(60_000)
                Scenario.BLOCKING_TIMEOUT -> {
                    // This interceptor terminates the chain before DNS. Simulate an extension calling execute() directly.
                    val client = Injekt.get<NetworkHelper>().client.newBuilder()
                        .addInterceptor { chain ->
                            val end = SystemClock.elapsedRealtime() + 20_000
                            while (!chain.call().isCanceled() && SystemClock.elapsedRealtime() < end) Thread.sleep(20)
                            blockedCallCancelled = chain.call().isCanceled()
                            throw java.io.IOException("fixture")
                        }
                        .build()
                    client.newCall(okhttp3.Request.Builder().url(baseUrl).build()).execute().close()
                }
                Scenario.AUTH -> if (manga.url.substringAfterLast('/').toInt() < 3) throw java.io.IOException("HTTP 404", IllegalStateException("Please sign in"))
                Scenario.AUTH_AGAIN -> throw java.io.IOException("HTTP 404. Войдите в аккаунт")
                Scenario.HEALTHY, Scenario.TIMED -> Unit
            }
            val number = manga.url.substringAfterLast('/').toInt()
            val latency = when (index) {
                0 -> listOf(250L, 1750L, 450L, 2050L, 1100L)[number % 5]
                1 -> 1700L
                else -> 350L
            }
            if (scenario == Scenario.TIMED) delay(latency)
            if (firstIndex != null) {
                val count = ScaledLibrary.size(firstIndex + number)
                check(chapters.size == count)
                // Independent catalogue response, newest first. Correct one publication date per
                // title to prove the update reached chapter reconciliation and wrote the result.
                val fresh = List(count) { order ->
                    val n = count - order
                    val url = "${manga.url}/$n"
                    check(chapters[order].url == url)
                    SChapter("Chapter $n", url, if (n == 1) ScaledLibrary.FIRST_UPLOAD else 0L, n.toFloat())
                }
                return SMangaUpdate(manga, fresh)
            }
            return SMangaUpdate(manga, chapters)
        }
    }

    @Test
    fun libraryWorkload() = runBlocking {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val manager = Injekt.get<SourceManager>()
        withTimeout(30_000) { manager.isInitialized.first { it } }
        // Register only in this test process. Application startup has already loaded bundled sources.
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val original = registry.value
        check(Injekt.get<GetLibraryManga>().await().isEmpty())
        try {
            registry.value = original + sources.associateBy { it.id }
            val setupStart = SystemClock.elapsedRealtime()
            val ids = restoreLibrary()
            LibraryUpdateSummary.setEnabled(store, true)
            Injekt.get<LibraryPreferences>().autoUpdateMetadata().set(full)
            if (full) {
                if (scale) scaledQueue(ids, setupStart) else fullQueue()
                return@runBlocking
            }
            val sync = Injekt.get<SyncPreferences>()
            check(sync.syncService().get() == SyncManager.SyncService.NONE.value)
            for (mode in listOf(2, 0)) {
                // Same real manual work chain with an unconnected Drive selection and with sync off.
                val service = if (mode == 2) SyncManager.SyncService.GOOGLE_DRIVE else SyncManager.SyncService.NONE
                sync.syncService().set(service.value)
                sources.forEach { it.seen.clear() }
                store.getInt(TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY, 0).set(mode)
                TakimiTimings.recordMemory(context)
                assertTrue(LibraryUpdateJob.startNow(context, mangaIds = ids))
                waitForWork("LibraryUpdate-manual")
                assertEquals(service.value, sync.syncService().get())
                val summary = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
                val result = checkNotNull(liveLibraryUpdate.lastResult()).snapshot
                assertEquals(1805, summary.librarySize)
                assertEquals(ids.size, summary.queued)
                assertEquals(ids.size, summary.successful)
                assertEquals(ids.size, summary.attempted)
                assertEquals(ids.size, result.processed)
                assertEquals(0, summary.unfinished)
                assertEquals(sizes, sources.map { it.seen.size })
                assertEquals(24, checkNotNull(summary.tail).remaining)
                assertTrue(checkNotNull(summary.tail?.durationMillis) > 0L)
                assertTrue(summary.sourceTimings.all { it.remoteLatency != null })
                android.util.Log.i("R3-queue", "mode=$mode " + LibraryUpdateSummary.preference(store).get())
                measureMemory()
            }
            checkRecovery(ids.take(6))
            checkPartialRestore(ids.first())
            checkLegacyFrozenBackup(ids.takeLast(13))
        } finally {
            LibraryUpdateSummary.setEnabled(store, false)
            registry.value = original
        }
    }

    private suspend fun measureMemory() {
        TakimiTimings.recordMemory(context)
        TakimiTimings.flushPending()
        val token = LibraryUpdateSummary.consentPreference(store).get()
        val metrics = checkNotNull(TakimiTimings.exportSnapshot(store, token))
        val samples = metrics.current.values.flatMap { it.samples }.filter { it.pssKb != null }
        val sample = samples.last { it.gcCountDelta != null && it.gcTimeDeltaMs != null }
        android.util.Log.i("R3-queue", "pss_kb=${sample.pssKb} gc_count=${sample.gcCountDelta} gc_ms=${sample.gcTimeDeltaMs} interval_ms=${sample.intervalMs}")
    }

    private suspend fun scaledQueue(ids: List<Long>, setupStart: Long) {
        val mode = InstrumentationRegistry.getArguments().getString("concurrency")
        ScaledLibrary.seed(ids)
        try {
            val history = ScaledLibrary.verify(0L)
            val ready = SystemClock.elapsedRealtime()
            android.util.Log.i("R3-queue", "full mode=$mode scale chapters=450000 history=$history setup_ms=${ready - setupStart}")
            fullQueue()
            val done = SystemClock.elapsedRealtime()
            ScaledLibrary.verify(ScaledLibrary.FIRST_UPLOAD)
            val verified = SystemClock.elapsedRealtime()
            android.util.Log.i(
                "R3-queue",
                "full mode=$mode scale verified=450000 corrected=1805 history=$history sessions=$history " +
                    "setup_ms=${ready - setupStart} work_ms=${done - ready} " +
                    "verify_ms=${verified - done} total_ms=${verified - setupStart}",
            )
        } finally {
            ScaledLibrary.cleanup()
        }
    }

    private suspend fun fullQueue() {
        val mode = InstrumentationRegistry.getArguments().getString("concurrency")!!.toInt()
        sources.forEach { it.scenario = Scenario.FULL }
        store.getInt(TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY, 0).set(mode)
        assertTrue(LibraryUpdateJob.startNow(context))
        // Only this disposable, emulator-only full queue exercises an actual interactive transition.
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val power = checkNotNull(context.getSystemService(android.os.PowerManager::class.java))
        fun key(name: String) {
            val descriptor = automation.executeShellCommand("input keyevent KEYCODE_$name")
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        withTimeout(if (scale) 640_000L else 420_000L) {
            while (liveLibraryUpdate.tailSnapshot() == null) delay(250)
        }
        suspend fun sample(interactive: Boolean, duration: Long): String {
            withTimeout(10_000L) { while (power.isInteractive != interactive) delay(100) }
            fun primary() = checkNotNull(liveLibraryUpdate.snapshot()).sources.single { it.total == 880 }
            val start = primary()
            delay(duration)
            val end = primary()
            check(power.isInteractive == interactive)
            return "${end.successful - start.successful}/${end.elapsedMillis - start.elapsedMillis}"
        }
        key("WAKEUP")
        val before = sample(true, 20_000L)
        val during = try {
            key("SLEEP")
            sample(false, 45_000L)
        } finally {
            key("WAKEUP")
        }
        val after = sample(true, 20_000L)
        android.util.Log.i("R3-queue", "full mode=$mode source880 successes/ms before=$before during=$during after=$after")
        waitForWork("LibraryUpdate-manual")
        val summary = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
        val main = summary.sourceTimings.single { it.queued == 880 }
        val report = checkNotNull(summary.power)
        val split = checkNotNull(main.power)
        android.util.Log.i("R3-queue", "full mode=$mode foreground=${summary.foregroundRequestAccepted} power=$report source880=$split")
        assertTrue(report.transitions >= 2)
        assertEquals(1805, report.windows.interactive.successful + report.windows.nonInteractive.successful)
        assertTrue(split.interactive.successful > 0)
        assertTrue(split.nonInteractive.elapsedMillis >= 30_000L)
        assertTrue(split.nonInteractive.successful > 0)
        assertEquals(880, split.interactive.successful + split.nonInteractive.successful)
        val tail = checkNotNull(summary.tail)
        android.util.Log.i("R3-queue", "full mode=$mode ms=${summary.elapsedMillis} ok=${summary.successful} queued=${summary.queued} tail=$tail main=$main")
        assertEquals("all_library", summary.selectionScope)
        assertEquals(true, summary.fetchDetails)
        assertEquals(1805, summary.queued)
        assertEquals(1805, summary.successful)
        assertEquals(1805, summary.attempted)
        assertEquals(0, summary.unfinished)
        if (scale) assertEquals(0L, summary.newChapters)
        assertEquals(541, tail.remaining)
        assertTrue(checkNotNull(tail.durationMillis) > 0L)
        assertEquals(21, summary.sourceCount)
        assertEquals(880, main.remoteLatency?.samples)
        val fetchTiming = checkNotNull(main.fetchTiming)
        assertEquals(880, fetchTiming.samples)
        assertEquals(0, fetchTiming.deadlines)
        assertEquals(0, fetchTiming.cancellations)
        assertTrue(report.start?.transport != null)
        assertTrue(report.end?.transport != null)
        assertEquals(if (mode == 0) 3 else 2, main.effectiveConcurrency)
        assertEquals(sizes, sources.map { it.seen.size })
    }

    private suspend fun checkRecovery(ids: List<Long>) {
        val source = sources.first()
        val manual = "LibraryUpdate-manual"
        val auto = "LibraryUpdate-auto"
        val prefs = Injekt.get<LibraryPreferences>()
        fun summary() = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
        suspend fun run(scenario: Scenario, limit: Int = ids.size): LibraryUpdateSummary {
            source.seen.clear()
            source.scenario = scenario
            assertTrue(LibraryUpdateJob.startNow(context, mangaIds = ids.take(limit)))
            waitForWork(manual)
            return summary().also {
                android.util.Log.i("R3-queue", "$scenario ok=${it.successful} deferred=${it.deferredReasons} failed=${it.failureReasons}")
                assertEquals(limit, it.queued)
                assertEquals(0, it.unfinished)
            }
        }
        source.seen.clear()
        source.scenario = Scenario.HOLD
        assertTrue(LibraryUpdateJob.startNow(context, mangaIds = ids))
        withTimeout(30_000) { while (source.seen.isEmpty()) delay(50) }
        assertTrue(!LibraryUpdateJob.startNow(context, mangaIds = ids))
        // KMK -->
        for (auto in listOf(false, true)) {
            check(
                kotlinx.coroutines.withTimeoutOrNull(400) {
                    LibraryUpdateJob.withRadarNetworkAccess(auto) { true }
                } == null,
            )
        }
        // KMK <--
        context.workManager.cancelUniqueWork(manual).result.await()
        withTimeout(30_000) {
            liveLibraryUpdate.result.first { it?.completion == LibraryUpdateLiveProgress.Completion.CANCELLED }
        }
        assertEquals(0, checkNotNull(liveLibraryUpdate.lastResult()).snapshot.processed)
        // KMK -->
        withTimeout(10000) { LibraryUpdateJob.withRadarNetworkAccess(automatic = false) { Unit } }
        check(
            kotlinx.coroutines.withTimeoutOrNull(400) {
                LibraryUpdateJob.withRadarNetworkAccess(automatic = true) { true }
            } == null,
        )
        // KMK <--
        assertEquals(ids.size, run(Scenario.HEALTHY).successful)
        val auth = run(Scenario.AUTH)
        assertEquals(3, auth.failureReasons["http_404_login_hint"])
        // KMK -->
        assertEquals(auth.failureReasons, auth.sourceTimings.single().failureReasons)
        assertEquals(3, auth.sourceTimings.single().remoteFailureDetails["fetch.http_404_login_hint"])
        val evidence = LibraryDiagnosticEvidence.collect(context)
        val exits = evidence.getJSONObject("recent_app_exit_reasons_at_preview")
        assertTrue(exits.keys().asSequence().sumOf { exits.getInt(it) } in 0..8)
        assertEquals(3, evidence.getJSONObject("favorite_error_journal").getInt("http_404_login_hint"))
        assertTrue(!evidence.toString().contains("Please sign in"))
        // KMK <--
        assertTrue(auth.authenticationReasons.isEmpty())
        assertEquals(3, auth.successful)
        assertEquals(0, auth.deferred)
        val errors = Injekt.get<GetLibraryUpdateErrorWithRelations>()
        val initial = errors.subscribeAll().first().filter { it.mangaId in ids }
        assertEquals(3, initial.size)
        checkNewerError(source, manual, initial.first().mangaId, initial.first().messageId)
        assertEquals(ids.size, run(Scenario.HEALTHY).successful)
        assertTrue(errors.subscribeAll().first().none { it.mangaId in ids })
        source.seen.clear()
        source.scenario = Scenario.REMOVED
        val change = Injekt.get<UpdateManga>()
        assertTrue(LibraryUpdateJob.startNow(context, mangaIds = ids.take(1)))
        withTimeout(30_000) { while (source.seen.isEmpty()) delay(50) }
        assertTrue(change.awaitUpdateFavorite(ids.first(), false))
        source.resume.complete(Unit)
        waitForWork(manual)
        assertEquals(1, summary().skipped)
        assertEquals(1, summary().attempted)
        assertEquals(0, summary().failed)
        assertTrue(change.awaitUpdateFavorite(ids.first(), true))

        checkPeriodicUpdate(ids, auto, prefs)
        android.util.Log.i("R3-queue", "cancel/restart, duplicate admission, periodic worker and auth recovery passed")
        store.getInt(TakimiUpdateAccelerator.MANGA_TIMEOUT_SEC_KEY, 20).set(8)
        val timeout = run(Scenario.TIMEOUT, 1)
        assertEquals(1, timeout.failureReasons["timeout"])
        assertEquals(1, timeout.sourceTimings.single().remoteFailureDetails["fetch.title_deadline"])
        val blocked = run(Scenario.BLOCKING_TIMEOUT, 1)
        assertTrue(source.blockedCallCancelled)
        assertEquals(1, blocked.failureReasons["timeout"])
        assertEquals(1, blocked.sourceTimings.single().remoteFailureDetails["fetch.title_deadline"])
        android.util.Log.i("R3-queue", "blocking call cancelled in ${blocked.elapsedMillis} ms")
        suspend fun network(enabled: Boolean) {
            val action = if (enabled) "enable" else "disable"
            val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
            for (service in listOf("wifi", "data")) {
                android.os.ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand("svc $service $action")).use { it.readBytes() }
            }
            val cm = checkNotNull(context.getSystemService(android.net.ConnectivityManager::class.java))
            withTimeout(45_000) { while ((cm.activeNetwork != null) != enabled) delay(100) }
        }
        try {
            network(false)
            val offline = run(Scenario.OFFLINE, 2)
            assertEquals(2, offline.deferredReasons["offline"])
            assertEquals(0, offline.failed)
        } finally {
            network(true)
        }
        assertEquals(ids.size, run(Scenario.HEALTHY).successful)
        context.notificationManager.cancel(Notifications.ID_LIBRARY_ERROR)
        assertEquals(3, run(Scenario.AUTH).failed)
        checkErrorNotification(source, manual)
        assertTrue(errors.subscribeAll().first().none { it.mangaId in ids })
    }

    private suspend fun checkNewerError(source: DelayedSource, manual: String, mangaId: Long, previous: Long) {
        val errors = Injekt.get<GetLibraryUpdateErrors>()
        source.seen.clear()
        source.scenario = Scenario.REPLACED_ERROR
        assertTrue(LibraryUpdateJob.startNow(context, mangaIds = listOf(mangaId)))
        val prompt = "HTTP 401. Требуется вход"
        try {
            withTimeout(30_000) { while (source.seen.isEmpty()) delay(50) }
            val messageId = Injekt.get<InsertLibraryUpdateErrorMessages>().insert(LibraryUpdateErrorMessage(-1L, prompt))
            Injekt.get<InsertLibraryUpdateErrors>().upsert(LibraryUpdateError(-1L, mangaId, messageId))
            assertTrue(errors.snapshot(setOf(mangaId)).getValue(mangaId).messageId != previous)
        } finally {
            source.finishRetry.complete(Unit)
        }
        waitForWork(manual)
        val result = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
        assertEquals(1, result.successful)
        assertEquals(prompt, errors.favoriteMessage(mangaId))
        assertEquals(prompt, eu.kanade.tachiyomi.ui.manga.SourceRadar.detectUpdateErrorForManga(mangaId))
    }

    private suspend fun checkErrorNotification(source: DelayedSource, manual: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val prefs = Injekt.get<LibraryPreferences>()
        val notifications = context.notificationManager
        fun currentError() = notifications.activeNotifications.firstOrNull { it.id == Notifications.ID_LIBRARY_ERROR }
        withTimeout(10_000) { while (currentError() == null) delay(100) }
        val notification = checkNotNull(currentError()).notification
        // KMK --> The notification exposes only a count and an action. Never show the raw login error.
        assertEquals(
            context.pluralStringResource(MR.plurals.notification_update_error, 3, 3),
            notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
        )
        assertEquals(
            context.stringResource(MR.strings.action_show_errors),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
        // KMK <--
        assertTrue(notification.flags and Notification.FLAG_AUTO_CANCEL != 0)
        val pending = checkNotNull(notification.contentIntent)
        assertTrue(pending.isActivity && pending.isImmutable)
        Injekt.get<BasePreferences>().shownOnboardingFlow().set(true)
        prefs.groupUpdateErrorsBySource().set(true)
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            instrumentation.waitForIdleSync()
            // Use the posted notification's actual intent while the app is visible.
            val options = ActivityOptions.makeBasic()
                .setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE)
            pending.send(activity, 0, null, null, null, null, options.toBundle())
            visible("Ошибки обновления")
            visible("Повторить для 3")
            tap("Открыть сайт")
            withTimeout(15_000) {
                var opened = false
                while (!opened) {
                    instrumentation.runOnMainSync {
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<WebViewActivity>().singleOrNull()?.let { web ->
                                assertEquals(source.baseUrl, web.intent.getStringExtra("url_key"))
                                assertEquals(source.id, web.intent.getLongExtra("source_key", -1L))
                                opened = true
                                web.finish()
                            }
                    }
                    if (!opened) delay(100)
                }
            }
            suspend fun retry(scenario: Scenario) {
                val previous = context.workManager.getWorkInfosForUniqueWork(manual).await().single().id
                source.seen.clear()
                source.scenario = scenario
                tap("Повторить для 3")
                withTimeout(30_000) {
                    while (context.workManager.getWorkInfosForUniqueWork(manual).await().none { it.id != previous }) delay(100)
                }
                waitForWork(manual)
                assertEquals(3, source.seen.size)
                val summary = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
                assertEquals(3, summary.queued)
                assertEquals(if (scenario == Scenario.HEALTHY) 0 else 3, summary.failed)
                assertEquals(if (scenario == Scenario.HEALTHY) 3 else 0, summary.successful)
            }
            val errors = Injekt.get<GetLibraryUpdateErrors>()
            val reviewed = errors.await()
            assertEquals(3, reviewed.size)
            assertTrue(reviewed.all { errors.isCurrent(it) })
            retry(Scenario.AUTH_AGAIN)
            assertTrue(reviewed.none { errors.isCurrent(it) })
            assertTrue(Injekt.get<DeleteLibraryUpdateErrors>().deleteUnchanged(reviewed).isEmpty())
            assertEquals(3, errors.await().size)
            tap(context.stringResource(MR.strings.action_menu_overflow_description))
            tap("Группировать по ошибке")
            visible(context.stringResource(KMR.strings.error_log_not_found_hint))
            visible("Открыть сайт")
            tap("Открыть Радар")
            visible("К проверке: 0")
            assertTrue(!FixtureUi.clickable("Найти решения").isEnabled)
            tap("Закрыть")
            assertTrue(!prefs.groupUpdateErrorsBySource().get())
            retry(Scenario.HEALTHY)
            // KMK -->
            visible(context.stringResource(KMR.strings.info_empty_library_update_errors))
            checkReviewedRemoval(reviewed.take(2))
            // KMK <--
            android.util.Log.i("R3-queue", "posted error intent, site, source retry and message retry passed")
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    // KMK --> A second failure can arrive after the user has reviewed the selection.
    private suspend fun checkReviewedRemoval(previous: List<LibraryUpdateError>) {
        val errors = Injekt.get<GetLibraryUpdateErrors>()
        val write = Injekt.get<InsertLibraryUpdateErrors>()
        val messages = Injekt.get<InsertLibraryUpdateErrorMessages>()
        val first = messages.insert(LibraryUpdateErrorMessage(-1L, "Stale review fixture"))
        val next = messages.insert(LibraryUpdateErrorMessage(-1L, "Fresh review fixture"))
        previous.forEach { write.upsert(LibraryUpdateError(-1L, it.mangaId, first)) }
        visible(context.stringResource(KMR.strings.takimi_update_retry_group, 2))
        val before = errors.await().single { it.mangaId == previous.first().mangaId }
        tap(context.stringResource(MR.strings.action_menu_overflow_description))
        tap(context.stringResource(MR.strings.action_select_all))
        tap(context.stringResource(MR.strings.action_delete))
        visible(context.stringResource(KMR.strings.error_log_remove_details, 2))
        write.upsert(before.copy(messageId = next))
        val replacement = errors.await().single { it.mangaId == before.mangaId }
        check(replacement.id == before.id && replacement.lastUpdate > before.lastUpdate && replacement.messageId == next)
        tap(context.stringResource(KMR.strings.error_log_remove_confirm))
        withTimeout(10_000) {
            while (errors.await() != listOf(replacement)) delay(50)
        }
        visible("Fresh review fixture")
        visible(context.stringResource(KMR.strings.takimi_update_retry_group, 1))
        assertEquals(listOf(before.mangaId), Injekt.get<DeleteLibraryUpdateErrors>().deleteUnchanged(listOf(replacement)))
        visible(context.stringResource(KMR.strings.info_empty_library_update_errors))
    }
    // KMK <--

    private suspend fun checkPeriodicUpdate(ids: List<Long>, name: String, prefs: LibraryPreferences) {
        val work = context.workManager
        suspend fun active() = work.getWorkInfosForUniqueWork(name).await().single { !it.state.isFinished }
        val source = sources.first()
        source.seen.clear()
        source.scenario = Scenario.HEALTHY
        val categoryName = "Scheduled fixture"
        Injekt.get<CreateCategoryWithName>().await(categoryName)
        val category = Injekt.get<GetCategories>().await().single { it.name == categoryName }
        for (id in ids) Injekt.get<SetMangaCategories>().awaitStrict(id, listOf(category.id))
        val manualOnly = checkNotNull(Injekt.get<GetManga>().awaitStrict(ids.last()))
        assertTrue(Injekt.get<UpdateManga>().awaitSetFetchInterval(manualOnly, FetchInterval.MANUAL_DISABLE))
        prefs.updateCategories().set(setOf(category.id.toString()))
        prefs.autoUpdateInterval().set(12)
        prefs.lastUpdatedTimestamp().set(0L)
        prefs.autoUpdateMangaRestrictions().set(emptySet())
        prefs.autoUpdateDeviceRestrictions().set(setOf(LibraryPreferences.DEVICE_CHARGING, LibraryPreferences.DEVICE_ONLY_ON_WIFI))
        store.getBoolean(TakimiUpdateAccelerator.SMART_WINDOW_ENABLED_KEY, false).set(false)
        try {
            assertTrue(LibraryUpdateJob.reconcilePeriodicTask(context))
            val original = active()
            assertEquals(TimeUnit.HOURS.toMillis(12), original.periodicityInfo?.repeatIntervalMillis)
            assertTrue(original.constraints.requiresCharging())
            assertTrue(LibraryUpdateJob.reconcilePeriodicTask(context))
            assertEquals(original.generation, active().generation)
            assertEquals(original.nextScheduleTimeMillis, active().nextScheduleTimeMillis)

            prefs.autoUpdateInterval().set(6)
            assertTrue(LibraryUpdateJob.reconcilePeriodicTask(context))
            assertEquals(TimeUnit.HOURS.toMillis(6), active().periodicityInfo?.repeatIntervalMillis)
            prefs.autoUpdateDeviceRestrictions().set(emptySet())
            assertTrue(LibraryUpdateJob.reconcilePeriodicTask(context))
            val updated = active()
            assertEquals(original.id, updated.id)
            assertTrue(!updated.constraints.requiresCharging() && updated.constraints.requiresBatteryNotLow())
            assertTrue(LibraryUpdateJob.reconcilePeriodicTask(context))
            assertEquals(updated.generation, active().generation)

            // Only advance the first due time on this disposable emulator. No explicit title selection.
            val due = PeriodicWorkRequestBuilder<LibraryUpdateJob>(6, TimeUnit.HOURS, 10, TimeUnit.MINUTES)
                .setId(updated.id)
                .addTag(name)
                .addTag("LibraryUpdate")
                .setConstraints(updated.constraints)
                .setNextScheduleTimeOverride(System.currentTimeMillis())
                .build()
            source.scenario = Scenario.PERIODIC
            work.updateWork(due).await()
            try {
                withTimeout(30_000) { while (source.seen.isEmpty()) delay(50) }
                assertEquals(WorkInfo.State.RUNNING, active().state)
                assertTrue(!LibraryUpdateJob.startNow(context, mangaIds = ids))
                assertTrue(work.getWorkInfosForUniqueWork("LibraryUpdate-manual").await().none { !it.state.isFinished })
            } finally {
                source.finishPeriodic.complete(Unit)
            }
            withTimeout(60_000) {
                while (source.seen.isEmpty() || active().state != WorkInfo.State.ENQUEUED ||
                    active().nextScheduleTimeMillis < System.currentTimeMillis() + TimeUnit.HOURS.toMillis(1)
                ) {
                    delay(150)
                }
            }
            val summary = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
            assertEquals(true, summary.automatic)
            assertEquals("library_categories", summary.selectionScope)
            assertEquals(1, summary.queueExclusions["manual_only"])
            assertEquals(1805 - ids.size, summary.scopeExclusions["not_included_category"])
            assertEquals(ids.size - 1, summary.successful)
            assertEquals(ids.size - 1, source.seen.size)
            assertTrue(manualOnly.url !in source.seen)
        } finally {
            prefs.autoUpdateInterval().set(0)
            assertTrue(!LibraryUpdateJob.reconcilePeriodicTask(context))
            prefs.updateCategories().set(emptySet())
        }
    }

    private fun fixtureRows(): List<BackupManga> {
        val assignment = if (full) {
            sources.flatMap { source -> List(sizes[source.index]) { ordinal -> source to ordinal } }
        } else {
            List(1805) { index -> sources[index % sources.size] to (index / sources.size) }
        }
        assertEquals(1805, assignment.size)
        return assignment.mapIndexed { index, (source, ordinal) ->
            val url = "/fixture/$ordinal"
            val chapter = BackupChapter("$url/1", "Chapter 1", chapterNumber = 1F, read = true, bookmark = true)
            BackupManga(source.id, url, "Queue $index", chapters = listOf(chapter), initialized = true).apply {
                if (scale) {
                    chapter.lastPageRead = 7
                    chapter.sourceOrder = ScaledLibrary.size(index) - 1L
                    status = ScaledLibrary.status(index)
                }
            }
        }
    }

    private suspend fun checkPartialRestore(id: Long) {
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        val options = RestoreOptions(true, false, true, false, false, false)
        fun snapshot(raw: String, rows: List<BackupManga> = emptyList()) = Backup(
            backupManga = rows,
            backupPreferences = listOf(BackupPreference(TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY, StringPreferenceValue(raw))),
        )
        val file = File(context.cacheDir, "partial.tachibk")
        val partial = snapshot("""{"unconfirmedFrozenCount":15}""", fixtureRows())
        GZIPOutputStream(file.outputStream()).use {
            it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), partial))
        }
        try {
            val errors = restorer.restore(file.getUriCompat(context), options)
            val counts = restorer.diagnosticCounts()
            android.util.Log.i("R3-queue", "partial archive $counts")
            assertEquals(0, errors)
            assertEquals(1805, counts["favorites_restored"])
            assertEquals(15, counts["backup_frozen_omitted"])
        } finally {
            file.delete()
        }

        val settings = options.copy(libraryEntries = false)
        // KMK --> Never attach freeze history to an unrelated shelf when category writes are disabled.
        val owner = checkNotNull(Injekt.get<GetManga>().awaitStrict(id))
        val shelf = Injekt.get<GetCategories>().await().single { it.name == "Scheduled fixture" }
        Injekt.get<SetMangaCategories>().awaitStrict(id, listOf(shelf.id))
        val frozen = snapshot(
            """{"frozenRecords":[{"sourceId":${owner.source},"url":"${owner.url}","frozenCategoryName":"Scheduled fixture","frozenAtMillis":1234}]}""",
        )
        val previous = TakimiLibraryAudit.exportFrozenRecordsStrict()
        val unrelated = snapshot(
            """{"frozenRecords":[{"sourceId":${owner.source},"url":"${owner.url}","frozenCategoryName":"Not this shelf","frozenAtMillis":1234}]}""",
        )
        assertEquals(1, restorer.restore(unrelated, settings, notifyCompletion = false))
        assertEquals(1, restorer.diagnosticCounts()["portable_frozen_match"])
        assertEquals(previous, TakimiLibraryAudit.exportFrozenRecordsStrict())
        assertTrue(Injekt.get<GetCategories>().await().none { it.name == "Not this shelf" })
        // KMK <--
        val storage = TakimiLibraryAudit.javaClass.getDeclaredField("storageFile").apply { isAccessible = true }
        val original = storage.get(TakimiLibraryAudit)
        // A regular file cannot be a parent directory. Exercise the real AtomicFile failure on this emulator only.
        val blocker = File.createTempFile("blocker", ".tmp", context.cacheDir)
        try {
            storage.set(TakimiLibraryAudit, File(blocker, "state.json"))
            val failures = restorer.restore(frozen, settings, notifyCompletion = false)
            android.util.Log.i("R3-queue", "blocked write ${restorer.diagnosticCounts()}")
            assertEquals(1, failures)
            assertEquals(1, restorer.diagnosticCounts()["portable_frozen_write"])
            assertEquals(0, restorer.omittedFrozen)
            assertEquals(previous, TakimiLibraryAudit.exportFrozenRecordsStrict())
        } finally {
            storage.set(TakimiLibraryAudit, original)
            blocker.delete()
        }
        assertEquals(0, restorer.restore(frozen, settings, notifyCompletion = false))
        assertTrue(TakimiLibraryAudit.exportFrozenRecordsStrict().any { it.mangaId == id && it.frozenCategoryId == shelf.id })
        assertEquals(1, restorer.restore(snapshot("{"), settings, notifyCompletion = false))
        assertEquals(1, restorer.diagnosticCounts()["portable_decode"])
        assertEquals(1805, Injekt.get<GetLibraryManga>().await().distinctBy { it.manga.id }.size)
        android.util.Log.i("R3-queue", "partial, write failure, retry and malformed metadata passed")
    }

    private suspend fun checkLegacyFrozenBackup(ids: List<Long>) {
        val shelf = Injekt.get<GetCategories>().await().single { it.name == "Scheduled fixture" }
        val owners = ids.map { checkNotNull(Injekt.get<GetManga>().awaitStrict(it)) }
        val audit = TakimiLibraryAudit
        val storage = audit.javaClass.getDeclaredField("storageFile").apply { isAccessible = true }
        val original = storage.get(audit)

        @Suppress("UNCHECKED_CAST")
        val state = audit.javaClass.getDeclaredField("_frozenByMangaId").apply { isAccessible = true }
            .get(audit) as MutableStateFlow<Map<Long, FrozenMangaRecord>>
        val previous = state.value
        val legacy = ids.associateWith { FrozenMangaRecord(it, emptyList(), shelf.id, 1.0, 100L, 100L) }
        val file = File(context.cacheDir, "legacy-review.json")
        try {
            storage.set(audit, file)
            state.value = previous + legacy
            val review = TakimiV21Coordinator.frozenCandidates()
            assertEquals(13, review.omitted)
            assertEquals(13, review.entries.count { it.reviewReason == "moved" })
            try {
                TakimiBackupManager.encodeNativeSnapshotWithWarnings(owners, allowUnconfirmedFrozen = false)
                error("Settings-only export silently omitted legacy marks")
            } catch (e: PortableSnapshotPolicy.IncompleteExport) {
                assertEquals(mapOf("frozen_legacy_unconfirmed" to 13), e.reasons)
            }
            val (raw, omitted) = TakimiBackupManager.encodeNativeSnapshotWithWarnings(owners, allowUnconfirmedFrozen = true)
            val partial = TakimiBackupManager.decodePortableSnapshot(raw)
            assertEquals(13, omitted)
            assertEquals(13, TakimiBackupManager.previewOmittedFrozen(raw))
            assertEquals(13, partial.unconfirmedFrozenCount)
            assertEquals(1, partial.frozenRecords.size)
            assertEquals(previous + legacy, state.value)

            // A shelf edit between the preview and confirmation must reject the whole batch.
            val edit = Injekt.get<SetMangaCategories>()
            edit.awaitStrict(ids.first(), listOf(shelf.id))
            try {
                assertTrue(!TakimiV21Coordinator.confirmFrozenReview(review.entries))
                assertEquals(previous + legacy, state.value)
            } finally {
                edit.awaitStrict(ids.first(), emptyList())
            }
            val current = ids.map { checkNotNull(Injekt.get<GetManga>().awaitStrict(it)) }
            assertTrue(TakimiV21Coordinator.confirmFrozenReview(review.entries))
            assertTrue(file.isFile)
            assertEquals(previous, state.value)
            val (verified, count) = TakimiBackupManager.encodeNativeSnapshotWithWarnings(current, allowUnconfirmedFrozen = false)
            val complete = TakimiBackupManager.decodePortableSnapshot(verified)
            assertEquals(0, count)
            assertEquals(0, TakimiBackupManager.previewOmittedFrozen(verified))
            assertEquals(0, complete.unconfirmedFrozenCount)
            assertEquals(partial.frozenRecords, complete.frozenRecords)
            assertEquals(current, ids.map { checkNotNull(Injekt.get<GetManga>().awaitStrict(it)) })
        } finally {
            storage.set(audit, original)
            state.value = previous
            file.delete()
        }
    }

    private suspend fun restoreLibrary(): List<Long> {
        val file = File(context.cacheDir, "queue.tachibk")
        val rows = fixtureRows()
        GZIPOutputStream(file.outputStream()).use { it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), Backup(rows))) }
        assertTrue(BackupRestoreJob.start(context, file.getUriCompat(context), RestoreOptions(true, false, false, false, false, false)))
        waitForWork("BackupRestore")
        file.delete()
        val start = SystemClock.elapsedRealtime()
        val library = Injekt.get<GetLibraryManga>().await().distinctBy { it.manga.id }
        assertEquals(1805, library.size)
        android.util.Log.i("R3-queue", "library_ms=${SystemClock.elapsedRealtime() - start}")
        return sources.flatMap { source ->
            library.filter { it.manga.source == source.id }.sortedBy { it.manga.url.substringAfterLast('/').toInt() }
                .take(sizes[source.index]).map { it.manga.id }
        }.also { assertEquals(sizes.sum(), it.size) }
    }

    private suspend fun waitForWork(name: String) {
        val work = context.workManager
        val result = withTimeout(if (full) 570_000L else 240_000L) {
            var info = work.getWorkInfosForUniqueWork(name).await().single()
            while (!info.state.isFinished) {
                delay(250)
                info = checkNotNull(work.getWorkInfoById(info.id).await())
            }
            info
        }
        assertEquals(name, WorkInfo.State.SUCCEEDED, result.state)
    }
}
// KMK <--
