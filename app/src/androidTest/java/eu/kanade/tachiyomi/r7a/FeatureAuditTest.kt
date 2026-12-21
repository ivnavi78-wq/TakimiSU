package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.download.DownloadJob
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.CategoryAutoRule
import eu.kanade.tachiyomi.ui.library.LibraryItem
import eu.kanade.tachiyomi.ui.library.SmartShelfRule
import eu.kanade.tachiyomi.ui.library.SmartShelfStore
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.library.buildSmartShelvesMap
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.stats.StatsScreenModel
import eu.kanade.tachiyomi.util.system.workManager
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.CheckboxState
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Date
import java.util.zip.ZipFile

// KMK -->
class FeatureAuditTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val schedule = File(context.filesDir, "fixture-schedule-id")
    private val categories = Injekt.get<GetCategories>()
    private val history = Injekt.get<HistoryRepository>()
    private val coordinator = TakimiV21Coordinator
    private val predictor = TakimiReleasePredictor
    private val engine = TakimiCategoryRuleEngine
    private val bridge = TakimiChapterBridgeStore
    private val downloads = Injekt.get<DownloadManager>()
    private val planner = SmartAheadDownloadPlanner
    private val source = FixtureSource()
    private val donorSource = source.id

    private class FixtureSource : HttpSource() {
        override val name = "Offline fixture"
        override val lang = "en"
        override val baseUrl = "https://fixture.invalid"
        override val supportsLatest = false

        @Volatile
        var fail = true

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            if (fail) throw java.io.IOException("Fixture page list failed")
            return listOf(Page(0, "/page", "$baseUrl/page.png"))
        }

        override suspend fun getImage(page: Page): Response {
            val bytes = ByteArrayOutputStream()
            val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, bytes))
            return Response.Builder()
                .request(Request.Builder().url("$baseUrl/page.png").build())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body(bytes.toByteArray().toResponseBody("image/png".toMediaType()))
                .build()
        }
    }

    private suspend fun prepareDownload() {
        val manager = Injekt.get<SourceManager>()
        withTimeout(30_000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        registry.value = registry.value + (source.id to source)
        planner.init(context)
        val root = File(context.filesDir, "fixture-downloads")
        check(root.isDirectory || root.mkdirs())
        Injekt.get<StoragePreferences>().selectDirectory(Uri.fromFile(root).toString())
        withTimeout(15_000) {
            val storage = Injekt.get<StorageManager>()
            while (storage.getDownloadsDirectory()?.uri?.path != File(root, "downloads").path) delay(50)
        }
        check(downloads.awaitQueueRestoration())
    }

    private suspend fun downloadAndRetry(donor: Manga) {
        val chapter = chapter(donor)
        val prefs = Injekt.get<DownloadPreferences>()
        prefs.downloadOnlyOverWifi().set(false)
        prefs.saveChaptersAsCBZ().set(true)
        val store = Injekt.get<PreferenceStore>()
        store.getBoolean(planner.ENABLED_PREF_KEY, false).set(true)
        store.getBoolean(planner.WIFI_ONLY_PREF_KEY, true).set(false)
        store.getInt(planner.MIN_BATTERY_PREF_KEY, 30).set(0)
        store.getInt(planner.AHEAD_COUNT_PREF_KEY, 2).set(1)
        planner.recordMangaOpened(donor.id)
        check(coordinator.runSmartAheadDownloads(context) == (1 to 0))
        check(downloads.getQueuedDownloadOrNull(chapter.id) != null)
        withTimeout(45_000) {
            while (context.workManager.getWorkInfosForUniqueWork("Downloader").await().none { it.state == WorkInfo.State.FAILED }) delay(100)
        }
        check(downloads.getQueuedDownloadOrNull(chapter.id)?.status == Download.State.ERROR)
        check(planner.verifiedCompletion(chapter.id) == null)
        source.fail = false
        DownloadJob.start(context)
        withTimeout(45_000) {
            while (planner.verifiedCompletion(chapter.id) == null || downloads.getQueuedDownloadOrNull(chapter.id) != null) delay(100)
        }
        assertArchive(donor)
    }

    private suspend fun assertArchive(donor: Manga): File {
        val chapter = chapter(donor)
        val record = checkNotNull(planner.verifiedCompletion(chapter.id))
        check(record.sourceId == donor.source && record.mangaId == donor.id && record.chapterUrl == chapter.url)
        val archive = File(checkNotNull(Uri.parse(checkNotNull(record.artifactUri)).path))
        check(archive.extension.equals("cbz", true))
        ZipFile(archive).use { zip ->
            val page = zip.entries().asSequence().single { it.name.endsWith(".png", true) }
            check(zip.getInputStream(page).use { it.readBytes() }.isNotEmpty())
        }
        return archive
    }

    private fun initialize() {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        predictor.init(context)
        engine.init(context)
        mihon.domain.migration.usecases.TakimiMigrationJournal.init(context)
        bridge.init(context)
        TakimiLibraryAudit.init(context)
    }

    private suspend fun manga(url: String, source: Long) =
        checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, source))

    private suspend fun seed(url: String, source: Long, tags: List<String>): Manga {
        val now = System.currentTimeMillis()
        val row = BackupManga(
            source,
            url,
            "Fixture $source",
            genre = tags,
            status = SManga.ONGOING,
            initialized = true,
            chapters = (1..5).map { n ->
                val release = now - (1L + (5 - n) * 7) * 86_400_000L
                BackupChapter(
                    "$url/$n",
                    "Chapter $n",
                    read = source == donorSource && n < 5,
                    dateUpload = release,
                    dateFetch = release,
                    chapterNumber = n.toFloat(),
                    sourceOrder = (5 - n).toLong(),
                )
            },
        )
        MangaRestorer().restore(row, emptyList())
        return manga(url, source)
    }

    private suspend fun chapter(manga: Manga) =
        Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id).single { it.chapterNumber == 5.0 }

    private suspend fun periodicId() = context.workManager.getWorkInfosForUniqueWork("LibraryUpdate-auto")
        .await().single { !it.state.isFinished }.id.toString()

    @Test
    fun seedFeatureAudit() = runBlocking {
        initialize()
        prepareDownload()
        check(Injekt.get<GetLibraryManga>().await().isEmpty())
        val primary = seed("/primary", 12, listOf("Action"))
        val donor = seed("/donor", donorSource, listOf("Action", "Horror"))
        check(bridge.registerBridge(primary.id, donor.id, donor.source, "Fixture", donor.url, 5.0))
        val event = HistoryUpdate(chapter(primary).id, Date(System.currentTimeMillis() - 60_000), 3000, "session-a")
        repeat(2) { history.recordReadingSession(event) }
        history.recordReadingSession(HistoryUpdate(chapter(donor).id, Date(), 5000, "session-b"))
        assertPeriods(8000, 2)
        downloadAndRetry(donor)
        chooseCategories(primary)
        assertSelection(primary)
        check(Injekt.get<UpdateManga>().awaitUpdateLastUpdate(primary.id))
        val prediction = predictor.computeAllOngoingPredictions().single { it.mangaId == primary.id }
        check(prediction.medianCycleDays == 7.0)
        assertPrediction(primary.id)
        // Persist the rename before the metadata commit. Recovery runs in another process.
        val previous = chapter(donor)
        val next = previous.copy(name = "Renamed chapter")
        val originals = Injekt.get<GetChaptersByMangaId>().awaitStrict(donor.id)
        check(downloads.prepareChapterRenames(donor, source, originals, listOf(previous to next)).isEmpty())
        Injekt.get<UpdateChapter>().awaitAllStrict(listOf(ChapterUpdate(previous.id, name = next.name)))
        check(chapter(donor).name == next.name)
        Injekt.get<LibraryPreferences>().autoUpdateInterval().set(12)
        check(LibraryUpdateJob.reconcilePeriodicTask(context))
        schedule.writeText(periodicId())
    }

    @Test
    fun resumeFeatureAudit() = runBlocking {
        initialize()
        prepareDownload()
        val primary = manga("/primary", 12)
        val donor = manga("/donor", donorSource)
        check(LibraryUpdateJob.reconcilePeriodicTask(context))
        check(periodicId() == schedule.readText())
        Injekt.get<LibraryPreferences>().autoUpdateInterval().set(0)
        check(!LibraryUpdateJob.reconcilePeriodicTask(context))
        assertPrediction(primary.id)
        assertSelection(primary)
        assertPeriods(8000, 2)
        val archive = assertArchive(donor)
        val renamed = chapter(donor)
        check(downloads.findChapterForReading(donor, renamed, source)?.uri?.path == archive.path)
        // Simulate a manual replacement at precisely the old URI, preserving a valid archive.
        val original = archive.readBytes()
        val replacement = ByteArrayOutputStream()
        java.util.zip.ZipOutputStream(replacement).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manual.png"))
            ZipFile(archive).use { old ->
                val image = old.entries().asSequence().single { it.name.endsWith(".png", true) }
                old.getInputStream(image).use { it.copyTo(zip) }
            }
            zip.closeEntry()
        }
        val manual = replacement.toByteArray()
        check(!manual.contentEquals(original))
        archive.writeBytes(manual)
        check(downloads.findChapterForReading(donor, renamed, source) == null)
        val chapter = renamed.copy(name = "Chapter 5")
        downloads.recoverChapterRenames(donor, source, listOf(chapter))
        check(archive.readBytes().contentEquals(manual))
        downloads.downloadChapters(donor, listOf(chapter), autoStart = false)
        check(planner.verifiedCompletion(chapter.id) == null)
        check(downloads.getQueuedDownloadOrNull(chapter.id) == null && archive.readBytes().contentEquals(manual))
        history.resetHistoryByMangaIds(listOf(donor.id))
        assertPeriods(3000, 1)
    }

    private suspend fun assertPrediction(id: Long) {
        val row = Injekt.get<GetLibraryManga>().await().first { it.id == id }
        fun deferred(current: LibraryManga) = predictor.shouldDeferInSmartWindow(
            id,
            true,
            row.manga.lastUpdate,
            sourceId = row.manga.source,
            url = row.manga.url,
            current = current,
        )
        check(deferred(row))
        check(!deferred(row.copy(chapterFlags = row.chapterFlags xor Manga.CHAPTER_SHOW_BOOKMARKED)))
        check(!deferred(row.copy(totalChapters = row.totalChapters + 1)))
        check(!deferred(row.copy(latestUpload = row.latestUpload + 1)))
    }

    private suspend fun assertPeriods(duration: Long, chapters: Int) {
        val stats = withTimeout(30_000) { StatsScreenModel().state.filterIsInstance<StatsScreenState.Success>().first() }
        val periods = checkNotNull(stats.takimiAnalytics).readingPeriods
        check(periods.map { it.days } == listOf(7, 30, 365))
        for (period in periods) {
            check(period.durationMs == duration && period.chapterCount == chapters && period.titleCount == 1)
        }
    }

    private suspend fun chooseCategories(primary: Manga) = coroutineScope {
        val create = Injekt.get<CreateCategoryWithName>()
        create.await("Manual fixture")
        create.await("Auto fixture")
        val manual = categories.await().single { it.name == "Manual fixture" }
        val auto = categories.await().single { it.name == "Auto fixture" }
        val rule = CategoryAutoRule(auto.id, includeTags = listOf("Action"), excludeTags = listOf("Horror"), exclusive = true)
        check(engine.importRules(listOf(rule)))
        check(!coordinator.applyManualCategorySelection(primary.copy(url = "/stale"), listOf(manual.id)))
        check(primary.id !in engine.manualLockedIds.value)

        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        val chosen = CompletableDeferred<Pair<List<Long>, List<Long>>>()
        try {
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    ChangeCategoryDialog(
                        initialSelection = persistentListOf(CheckboxState.State.None(manual), CheckboxState.State.None(auto)),
                        onDismissRequest = {},
                        onEditCategories = {},
                        onConfirm = { include, exclude -> chosen.complete(include to exclude) },
                    )
                }
            }
            FixtureUi.tap(manual.name)
            check(coordinator.runBulkCategorySort().first == 1)
            check(categories.await(primary.id).single().id == auto.id)
            FixtureUi.tap(context.stringResource(MR.strings.action_ok))
            val choice = withTimeout(5000) { chosen.await() }
            val competing = async(Dispatchers.IO) { coordinator.runBulkCategorySort() }
            check(coordinator.applyManualCategorySelection(primary, choice.first, choice.second))
            competing.await()
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private suspend fun assertSelection(primary: Manga) {
        check(primary.id in engine.manualLockedIds.value)
        check(coordinator.runBulkCategorySort().first == 0)
        val shelf = SmartShelfRule(-10101L, "Filtered", includeGenres = "Action", excludeGenres = "Horror")
        val started = shelf.copy(id = -10102L, onlyStarted = true, hideWhenEmpty = true)
        val items = Injekt.get<GetLibraryManga>().await().map {
            LibraryItem(it.copy(chapterFlags = Manga.CHAPTER_SHOW_BOOKMARKED))
        }
        val groups = buildSmartShelvesMap(items, SmartShelfStore.serialize(listOf(shelf, started)))
        check(groups.keys.single().id == shelf.id && groups.values.single() == listOf(primary.id))
        check(!coordinator.applyManualCategorySelection(primary, listOf(shelf.id)))
        check(categories.await(primary.id).single().name == "Manual fixture")
    }
}
// KMK <--
