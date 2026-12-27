package eu.kanade.tachiyomi.r7a

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.openBackupInput
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.writeDiagnosticDocument
import eu.kanade.tachiyomi.data.backup.writeNewDocument
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.reader.ScanGpuPreset
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.ChapterProgressConflict
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.MigrationMetadata
import mihon.domain.migration.usecases.StaleChapterReview
import mihon.domain.migration.usecases.TakimiMigrationJournal
import mihon.domain.migration.usecases.TakimiMigrationJournal.Stage
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

// KMK -->
class TransferContractsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = TakimiMigrationJournal
    private val source = 7689123L
    private val notes = MangaNotesStore

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val provider = instrumentation.context.packageName

    private fun document(id: String) = android.provider.DocumentsContract.buildDocumentUri("$provider.r7a.documents", id)

    private fun grants(action: String) {
        val command = "am start -W -a $action -n $provider/dev.takimisu.fixture.DocumentGrant"
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes()
        }
    }

    @Test
    fun verifyDocuments() = runBlocking<Unit> {
        val resolver = context.contentResolver
        val bytes = ByteArray(49161) { (it % 239).toByte() }
        for (scenario in listOf("cancel", "revoke", "complete")) {
            val uri = checkNotNull(
                resolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "takimi-fixture.json")
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    },
                ),
            )
            try {
                // MediaStore may insert only a pending row. CreateDocument hands us an actual empty file.
                checkNotNull(resolver.openFileDescriptor(uri, "rw")).use { check(it.statSize == 0L) }
                if (scenario == "revoke") {
                    val store = Injekt.get<PreferenceStore>()
                    check(LibraryUpdateSummary.setEnabled(store, true))
                    val token = checkNotNull(LibraryUpdateSummary.begin(store))
                    var checks = 0
                    val saved = writeDiagnosticDocument(resolver, uri, bytes) {
                        if (++checks == 5) check(LibraryUpdateSummary.setEnabled(store, false))
                        LibraryUpdateSummary.consentPreference(store).get() == token
                    }
                    check(!saved && checks == 5)
                    val partial = checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }
                    check(partial.size in 1 until bytes.size && partial.contentEquals(bytes.copyOf(partial.size)))
                    check(!writeDiagnosticDocument(resolver, uri, bytes) { false })
                } else if (scenario == "cancel") {
                    var checks = 0
                    val e = runCatching {
                        writeNewDocument(resolver, uri, bytes) {
                            if (++checks == 5) throw CancellationException("revoked")
                        }
                    }.exceptionOrNull()
                    if (e !is CancellationException) throw AssertionError("Cancellation expected after $checks checks", e)
                    check(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.size in 1 until bytes.size)
                } else {
                    writeNewDocument(resolver, uri, bytes)
                    val again = runCatching { writeNewDocument(resolver, uri, byteArrayOf(42)) }
                    check(again.exceptionOrNull() is IOException)
                    check(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.contentEquals(bytes))
                }
            } finally {
                check(resolver.delete(uri, null, null) == 1)
            }
        }
        // KMK --> CI force-stops the target after this method. Keep a valid backup alongside a
        // cancelled SAF export so the next process can test both without resetting the provider.
        grants("r7a.export")
        MangaRestorer(false).restore(BackupManga(source, "/saf", "SAF"), emptyList())
        BackupCreator(context, false).backup(document("previous"), BackupOptions())
        var checks = 0
        val cancelled = runCatching {
            writeNewDocument(resolver, document("interrupted"), bytes) {
                if (++checks == 5) throw CancellationException("Cancelled during SAF upload")
            }
        }.exceptionOrNull()
        check(cancelled is CancellationException && checks == 5)
        val partial = checkNotNull(resolver.openInputStream(document("interrupted"))).use { it.readBytes() }
        check(partial.size in 1 until bytes.size && partial.contentEquals(bytes.copyOf(partial.size)))
        // KMK <--
    }

    // KMK --> Observe cancellation inside a separate DocumentsProvider process.
    private suspend fun cancelDuringOpen() = coroutineScope {
        val resolver = context.contentResolver
        val projection = arrayOf(android.provider.DocumentsContract.Document.COLUMN_SUMMARY)
        fun state(id: String) = resolver.query(document(id), projection, null, null, null)?.use {
            check(it.moveToFirst())
            it.getString(0)
        }
        val timeout = runCatching {
            resolver.openBackupInput(document("blocked-open"), {}, idleMillis = 750).use { it.read() }
        }.exceptionOrNull()
        check(timeout is java.io.InterruptedIOException && state("blocked-open") == "cancelled")
        val store = RestoreInputStore(context)
        val id = java.util.UUID.randomUUID()
        val reader = launch(Dispatchers.IO) { store.stage(id, document("cancel-open")) }
        withTimeout(5_000) {
            while (state("cancel-open") != "waiting") delay(50)
            reader.cancelAndJoin()
        }
        check(reader.isCancelled && state("cancel-open") == "cancelled" && !store.file(id).exists())
        // The transfer outlasts the idle limit, but each chunk arrives in time.
        val paced = resolver.openBackupInput(document("paced"), {}, idleMillis = 1_000).use { it.readBytes() }
        check(paced.contentEquals(ByteArray(8) { it.toByte() }))
    }

    // Cancel only once the worker holds the gate and is blocked on provider readback.
    private suspend fun cancelDuringVerification() {
        val uri = document("native-cancel")
        val work = WorkManager.getInstance(context)
        check(BackupCreateJob.startNow(context, uri, BackupOptions()))
        val request = work.getWorkInfosForUniqueWork("BackupCreator:manual").await().single { !it.state.isFinished }
        val projection = arrayOf(android.provider.DocumentsContract.Document.COLUMN_SUMMARY)
        fun reading() = context.contentResolver.query(uri, projection, null, null, null)?.use {
            it.moveToFirst() && it.getString(0) == "verifying"
        } == true
        withTimeout(20_000) { while (!reading()) delay(50) }
        check(RestoreMutationGate.mutex.isLocked)
        work.cancelWorkById(request.id).result.await()
        withTimeout(5_000) { while (RestoreMutationGate.mutex.isLocked) delay(50) }
        check(work.getWorkInfoById(request.id).await()?.state == WorkInfo.State.CANCELLED)
        // Verification was interrupted after close. The full payload is still recoverable.
        check(BackupDecoder(context).decode(uri).backupManga.any { it.url == "/saf" })
    }
    // KMK <--

    @Test
    fun documentProviderFailures() = runBlocking<Unit> {
        val resolver = context.contentResolver
        val bytes = ByteArray(65541) { (it % 247).toByte() }
        try {
            // KMK --> Renew grants without deleting files left by the previous process.
            grants("r7a.resume")
            val creator = BackupCreator(context, false)
            fun contents(id: String) = checkNotNull(resolver.openInputStream(document(id))).use { it.readBytes() }
            val previous = contents("previous")
            val interrupted = contents("interrupted")
            check(interrupted.size in 1 until 49161 && interrupted.indices.all { interrupted[it] == (it % 239).toByte() })
            check(BackupDecoder(context).decode(document("previous")).backupManga.any { it.url == "/saf" })
            for (id in listOf("previous", "interrupted")) {
                check(runCatching { creator.backup(document(id), BackupOptions()) }.exceptionOrNull() is IOException)
            }
            // A document-shaped path from an ordinary provider still needs the resolver's typed open.
            val typed = android.provider.DocumentsContract.buildDocumentUri("$provider.r7a.typed", "x")
            check(!android.provider.DocumentsContract.isDocumentUri(context, typed))
            resolver.openBackupInput(typed, {}).use { check(it.read() == 42 && it.read() == -1) }
            // The grant is real and the provider lives in another process.
            cancelDuringOpen()
            val timeout = runCatching {
                resolver.openBackupInput(document("stalled"), {}, idleMillis = 250).use { it.read() }
            }.exceptionOrNull()
            check(timeout is java.io.InterruptedIOException) { "A stalled provider was accepted" }
            var polls = 0
            var reading = false
            val cancelled = runCatching {
                resolver.openBackupInput(document("stalled"), {
                    if (reading && ++polls == 2) throw CancellationException("Cancelled during poll")
                }).use {
                    reading = true
                    it.read(ByteArray(16))
                }
            }.exceptionOrNull()
            check(cancelled is CancellationException && polls == 2)
            check(runCatching { BackupDecoder(context).decode(document("failed-pipe")) }.exceptionOrNull() is IOException)
            // KMK <--
            writeNewDocument(resolver, document("verified"), bytes)
            for (id in listOf("short", "corrupt", "extra", "unavailable", "close")) {
                val failure = runCatching { writeNewDocument(resolver, document(id), bytes) }
                check(failure.exceptionOrNull() is IOException) { "Provider fault accepted: $id" }
            }
            // KMK --> Prove the short output is stable and the close failure follows a complete transfer.
            repeat(2) { check(contents("short").contentEquals(bytes.copyOf(bytes.size - 1))) }
            java.io.DataInputStream(checkNotNull(resolver.openInputStream(document("close")))).use { stream ->
                val full = ByteArray(bytes.size)
                stream.readFully(full)
                check(full.contentEquals(bytes))
                check(runCatching { stream.read() }.exceptionOrNull() is IOException)
            }
            // Fail the actual worker and make the next request reacquire the mutation gate.
            suspend fun worker(name: String, expected: WorkInfo.State, start: suspend () -> Boolean) {
                val manager = WorkManager.getInstance(context)
                val previous = manager.getWorkInfosForUniqueWork(name).await().map { it.id }.toSet()
                check(start())
                withTimeout(30_000) {
                    var result = manager.getWorkInfosForUniqueWork(name).await().single { it.id !in previous }
                    while (!result.state.isFinished) {
                        delay(100)
                        result = checkNotNull(manager.getWorkInfoById(result.id).await())
                    }
                    check(result.state == expected) { "Expected $expected, got ${result.state}" }
                }
            }
            for (id in listOf("native-short", "native-swapped-short", "native-close", "native-denied", "native-replaced")) {
                worker("BackupCreator:manual", WorkInfo.State.FAILED) {
                    BackupCreateJob.startNow(context, document(id), BackupOptions())
                }
            }
            check(contents("native-short").first() == 0x1f.toByte())
            check(runCatching { BackupDecoder(context).decode(document("native-short")) }.exceptionOrNull() is IOException)
            check(contents("native-swapped-short").contentEquals(byteArrayOf(77)))
            check(contents("native-denied").isEmpty())
            check(contents("native-replaced").contentEquals(byteArrayOf(77)))
            check(checkNotNull(resolver.openInputStream(document("native-close"))).use { it.read() } == 0x1f)
            cancelDuringVerification()
            worker("BackupCreator:manual", WorkInfo.State.SUCCEEDED) {
                BackupCreateJob.startNow(context, document("native"), BackupOptions())
            }
            check(runCatching { creator.backup(document("open-failed"), BackupOptions()) }.isFailure)
            // KMK <--
            val held = checkNotNull(resolver.openInputStream(document("open-failed"))).use { it.readBytes() }
            check(held.contentEquals(byteArrayOf(77)))
            check(contents("previous").contentEquals(previous))
            check(contents("interrupted").contentEquals(interrupted))
            check(BackupDecoder(context).decode(document("native")).backupManga.any { it.url == "/saf" })
            check(checkNotNull(resolver.openInputStream(document("verified"))).use { it.readBytes() }.contentEquals(bytes))

            // KMK --> Native rows remain recoverable even when an optional portable section cannot be decoded.
            val damaged = Backup(
                listOf(BackupManga(source, "/saf", "SAF")),
                backupPreferences = listOf(BackupPreference(TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY, StringPreferenceValue("{"))),
            )
            val retryFile = java.io.File(context.cacheDir, "partial-retry.tachibk")
            try {
                retryFile.writeBytes(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), damaged))
                val uri = android.net.Uri.fromFile(retryFile)
                val selected = RestoreOptions(true, false, true, false, false, false)
                val decoder = BackupDecoder(context)
                val digest = decoder.decodePreview(uri).second
                val approved = retryFile.readBytes()
                val replacement = Injekt.get<ProtoBuf>().encodeToByteArray(
                    Backup.serializer(),
                    damaged.copy(backupManga = listOf(BackupManga(source, "/alt", "ALT"))),
                )
                check(approved.size == replacement.size)
                val store = RestoreInputStore(context)
                val id = java.util.UUID.randomUUID()
                val constrained = RestoreInputStore(context) { approved.size - 1L }
                check(runCatching { constrained.stage(id, uri) }.exceptionOrNull() is IOException)
                check(!store.file(id).exists())
                retryFile.writeBytes(replacement)
                check(runCatching { store.stage(id, uri, digest) }.exceptionOrNull() is IOException)
                check(!store.file(id).exists())
                check(runCatching { BackupRestoreJob.start(context, uri, selected, expectedDigest = digest) }.exceptionOrNull() is IOException)
                retryFile.writeBytes(approved)
                try {
                    check(store.stage(id, uri, digest) == digest)
                    retryFile.writeBytes(replacement)
                    check(decoder.decodeStaged(id, digest) {}.backupManga.single().url == "/saf")
                    store.file(id).writeBytes(replacement)
                    check(runCatching { decoder.decodeStaged(id, digest) {} }.exceptionOrNull() is IOException)
                } finally {
                    store.file(id).delete()
                    retryFile.writeBytes(approved)
                }
                worker("BackupRestore", WorkInfo.State.FAILED) { BackupRestoreJob.start(context, uri, selected, expectedDigest = digest) }
                check(manga("/saf").favorite)
                worker("BackupRestore", WorkInfo.State.SUCCEEDED) {
                    BackupRestoreJob.start(context, uri, selected.copy(appSettings = false))
                }
                check(manga("/saf").favorite)
            } finally {
                retryFile.delete()
            }
            // KMK <--

            // Fresh grant and file, with all records created by the production restorer.
            grants("r7a.end")
            grants("r7a.export")
            val rows = List(1812) { i ->
                val ch = BackupChapter("/chapter/$i", "Page $i", "Team", bookmark = i % 2 == 0, chapterNumber = 1f)
                BackupManga(source, "/bulk/$i", "Volume $i", chapters = listOf(ch), initialized = true)
            }
            val restorer = BackupRestorer(context, BackupNotifier(context), false)
            val options = RestoreOptions(true, false, false, false, false, false)
            check(restorer.restore(Backup(rows), options, notifyCompletion = false) == 0)
            val decoded = sampleHeap {
                val start = android.os.SystemClock.elapsedRealtime()
                creator.backup(document("native"), BackupOptions())
                val duration = android.os.SystemClock.elapsedRealtime() - start
                android.util.Log.i("R2-export", "verified_ms=$duration")
                BackupDecoder(context).decode(document("native")).backupManga
            }
            val index = decoded.associateBy { it.url }
            check(decoded.size == 1813 && index.size == 1813 && "/saf" in index)
            rows.forEach { expected ->
                val saved = index.getValue(expected.url)
                check(saved.source == expected.source && saved.favorite && saved.title == expected.title)
                val actual = saved.chapters.single()
                val wanted = expected.chapters.single()
                check(actual.url == wanted.url && actual.scanlator == wanted.scanlator && actual.bookmark == wanted.bookmark)
            }
            android.util.Log.i("R2-export", "favorites=1813 chapters=1812 pss_kib=${android.os.Debug.getPss()}")
        } finally {
            grants("r7a.end")
        }
    }

    private suspend fun <T> sampleHeap(operation: suspend () -> T): T = coroutineScope {
        val runtime = Runtime.getRuntime()
        fun heap() = (runtime.totalMemory() - runtime.freeMemory()) / 1024L
        val before = heap()
        var high = before
        var count = 1
        val sampler = launch(Dispatchers.Default) {
            while (isActive) {
                high = maxOf(high, heap())
                count++
                delay(20)
            }
        }
        try {
            operation()
        } finally {
            sampler.cancelAndJoin()
            val after = heap()
            android.util.Log.i("R2-export", "heap_kib=$before,${maxOf(high, after)},$after samples=${count + 1}")
        }
    }

    private suspend fun manga(url: String) = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, source))

    private val pages = TakimiPageBookmarkStore
    private suspend fun chapter(id: Long) = Injekt.get<GetChaptersByMangaId>().awaitStrict(id, applyFilter = false).single()

    @Test
    fun portableBookmarks() = runBlocking<Unit> {
        val restorer = MangaRestorer(false)
        suspend fun restoreRows() = listOf(source, source + 1L).mapIndexed { i, sourceId ->
            val ch = BackupChapter("/same", "Chapter 7", "Group$i", chapterNumber = 7f)
            restorer.restore(BackupManga(sourceId, "/series", "Series", chapters = listOf(ch)), emptyList())
            checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("/series", sourceId)).id
        }
        val firstOwners = restoreRows()
        firstOwners.forEachIndexed { i, id ->
            check(pages.addOrUpdateChecked(id, chapter(id).id, 7.0, "Chapter 7", 2, "mark$i"))
        }
        val json = TakimiBackupManager.exportPortableJson()
        check("chapterScanlator" in json)
        val initial = firstOwners.map { pages.getForManga(it).single() }
        initial.forEach { mark ->
            check(pages.removeChecked(mark.id))
            check(Injekt.get<UpdateManga>().await(MangaUpdate(mark.mangaId, url = "/previous", favorite = false)))
        }
        val owners = restoreRows()
        val expected = owners.mapIndexed { i, id ->
            val target = chapter(id).id
            check(id !in firstOwners && initial.none { it.chapterId == target })
            initial[i].copy(id = "${id}_${target}_2", mangaId = id, chapterId = target)
        }
        val partial = TakimiBackupManager.importPortableJson(json.replace("Group0", "Changed"))
        check(!partial.success && pages.getForManga(owners.first()).isEmpty())
        check(pages.getForManga(owners.last()).single() == expected.last())
        repeat(2) {
            val restored = TakimiBackupManager.importPortableJson(json)
            check(restored.success) { restored.message }
            check(owners.map { pages.getForManga(it).single() } == expected)
        }
        check(!pages.importAllChecked(listOf(expected.first().copy(label = "conflict"))))
        check(pages.getForManga(owners.first()).single() == expected.first())
        check(firstOwners.all { pages.getForManga(it).isEmpty() })
    }

    @Test
    fun mergeNotesAndBookmarks() = runBlocking<Unit> {
        val restorer = MangaRestorer(false)
        for ((path, note) in listOf("/keep" to "chapter 120", "/drop" to "chapter 12")) {
            val ch = BackupChapter("/shared", "Chapter 1", "Team", bookmark = path == "/drop", chapterNumber = 1f)
            restorer.restore(BackupManga(source, path, path, dateAdded = 123, chapters = listOf(ch), notes = note), emptyList())
            notes.setNote(manga(path).id, note)
        }
        val keep = manga("/keep").id
        val drop = manga("/drop").id
        check(pages.addOrUpdateChecked(drop, chapter(drop).id, 1.0, "Chapter 1", 3, "label"))
        val db = Injekt.get<DatabaseHandler>()
        val driver = Injekt.get<SqlDriver>()
        suspend fun sql(statement: String) = db.await(true) { driver.execute(null, statement, 0).value }
        sql(
            "CREATE TRIGGER fail_drop BEFORE UPDATE OF favorite ON mangas " +
                "WHEN old._id = $drop AND new.favorite = 0 BEGIN SELECT RAISE(ABORT, 'fixture'); END",
        )
        try {
            check(!TakimiV21Coordinator.mergeDuplicatePair(keep, drop))
            check(manga("/drop").favorite && manga("/keep").favorite)
            check(journal.pending().single().stage == Stage.BRIDGE_SAVED)
        } finally {
            sql("DROP TRIGGER fail_drop")
        }
        val combined = "chapter 120\n\nchapter 12"
        check(manga("/keep").notes == combined)
        check(notes.notesMap.value[keep] == combined)
        notes.setNote(keep, "$combined\n\nmanual")
        check(TakimiV21Coordinator.mergeDuplicatePair(keep, drop))
        check(manga("/keep").favorite && !manga("/drop").favorite && journal.pending().isEmpty())
        check(manga("/keep").notes == combined && notes.notesMap.value[keep] == "$combined\n\nmanual")
        val kept = chapter(keep)
        val mark = pages.getForManga(keep).single()
        check(kept.bookmark && mark.chapterId == kept.id && mark.pageIndex == 3 && mark.label == "label")
    }

    // KMK -->
    @Test
    fun approvedChapterTransfer() = runBlocking<Unit> {
        var duringFetch: suspend () -> Unit = {}
        val remote = object : HttpSource() {
            override val name = "Numbered transfer fixture"
            override val lang = "en"
            override val baseUrl = "https://fixture.invalid"
            override val supportsLatest = false

            override suspend fun getMangaUpdate(
                manga: SManga,
                chapters: List<SChapter>,
                fetchDetails: Boolean,
                fetchChapters: Boolean,
            ): SMangaUpdate {
                check(fetchChapters && chapters.size == 3)
                duringFetch()
                return SMangaUpdate(manga, chapters)
            }
        }
        val manager = Injekt.get<SourceManager>()
        withTimeout(30_000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val original = registry.value
        try {
            registry.value = original + (remote.id to remote)
            val restorer = MangaRestorer(false)
            val before = (1..4).map {
                BackupChapter("/old/$it", "Том 1 Глава $it", "Old", read = it != 2, bookmark = it == 1, chapterNumber = it.toFloat())
            }
            val after = listOf(1, 2, 4).map {
                BackupChapter("/new/$it", "Глава $it", "New", chapterNumber = it.toFloat())
            }
            restorer.restore(BackupManga(source, "/old", "Work", chapters = before, dateAdded = 123, initialized = true), emptyList())
            restorer.restore(BackupManga(remote.id, "/new", "Work", chapters = after, favorite = false, initialized = true), emptyList())
            val old = manga("/old")
            suspend fun target() = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await("/new", remote.id))
            val next = target()
            val move = Injekt.get<MigrateMangaUseCase>()
            val chapters = Injekt.get<GetChaptersByMangaId>()
            suspend fun saved() = chapters.awaitStrict(next.id, applyFilter = false).associateBy { it.chapterNumber }
            val flags = setOf(MigrationFlag.CHAPTER)
            // Cancel while the extension is preparing data. No local writes should be observable.
            val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
            duringFetch = {
                entered.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            }
            withTimeout(30_000) {
                val pending = launch { move.migrateVerifiedRadar(old, next, flags) }
                entered.await()
                pending.cancelAndJoin()
            }
            check(journal.pending().isEmpty() && manga("/old") == old && target() == next)
            // Simulate a same-second unfavorite and re-add during the network operation.
            // Reapply the original clock to make the test deterministic across second boundaries.
            duringFetch = {
                val driver = Injekt.get<SqlDriver>()
                Injekt.get<DatabaseHandler>().await(true) {
                    driver.execute(null, "UPDATE mangas SET favorite=0 WHERE _id=${old.id}", 0).value
                    driver.execute(null, "UPDATE mangas SET favorite=1 WHERE _id=${old.id}", 0).value
                    driver.execute(null, "UPDATE mangas SET favorite_modified_at=${old.favoriteModifiedAt ?: "NULL"} WHERE _id=${old.id}", 0).value
                }
            }
            val changed = runCatching { move.migrateVerifiedRadar(old, next, flags) }.exceptionOrNull()
            check(changed is IllegalStateException && changed.message?.startsWith("Original library state changed") == true)
            val readded = manga("/old")
            check(readded.favorite && readded.dateAdded == old.dateAdded && readded.favoriteModifiedAt == old.favoriteModifiedAt)
            check(readded.version == old.version + 2 && target() == next && journal.pending().isEmpty())
            duringFetch = {}
            val refused = runCatching { move.migrateVerifiedRadar(old, next, flags) }.exceptionOrNull()
            check(refused is ChapterProgressConflict) { "Expected a progress conflict, got $refused" }
            val first = refused.numbered
            check(first.read == 3 && first.keptRead == 2 && first.missingNumbers == listOf("3"))
            check(manga("/old").favorite && !target().favorite && journal.pending().isEmpty())
            val row = saved().getValue(2.0)
            Injekt.get<UpdateChapter>().awaitAllStrict(listOf(ChapterUpdate(row.id, bookmark = true)))
            val stale = runCatching { move.moveByNumber(old, next, flags, first, radar = true) }.exceptionOrNull()
            check(stale is StaleChapterReview) { "Expected a changed review, got $stale" }
            check(manga("/old").favorite && !target().favorite && journal.pending().isEmpty())
            check(saved().values.none { it.read })
            val review = move.previewMove(old, next, byNumber = true)
            move.moveByNumber(old, next, emptySet(), review, radar = true)
            check(!manga("/old").favorite && target().favorite && journal.pending().isEmpty())
            val verified = saved()
            check(verified.filterValues { it.read }.keys == setOf(1.0, 4.0))
            check(verified.filterValues { it.bookmark }.keys == setOf(1.0, 2.0))
            MigrationRefreshChecks().verify(registry)
        } finally {
            registry.value = original
        }
    }
    // KMK <--

    // KMK -->
    private val bridges = TakimiChapterBridgeStore
    private val revisionScenarios = listOf("rollback", "commit", "user-edit", "destination-aba", "stale-graph")

    private suspend fun attachBridge(key: String, ownerId: Long) {
        val row = BackupChapter("$key/read", "Chapter 10", read = true, chapterNumber = 10f)
        MangaRestorer(false).restore(BackupManga(source, "$key/donor", "Donor", favorite = false, chapters = listOf(row)), emptyList())
        val donor = manga("$key/donor")
        check(bridges.registerBridge(ownerId, donor.id, source, "fixture", donor.url, 10.0))
    }

    private suspend fun verifyBridge(key: String, moved: Boolean) {
        val expected = manga(if (moved) "$key/target" else "$key/source")
        val donor = manga("$key/donor")
        val link = checkNotNull(bridges.getLinkForBridge(donor.id))
        check(link.primaryMangaId == expected.id && link.bridgeUrl == donor.url)
        check(link.readRecords.single().chapterId == chapter(donor.id).id)
    }

    @Test
    fun seedMigrationCheckpoints() = runBlocking<Unit> {
        check(journal.pending().isEmpty())
        bridges.init(context)
        for (step in Stage.entries) {
            val key = "/migration/${step.name}"
            for (url in listOf("$key/source", "$key/target")) {
                MangaRestorer(false).restore(BackupManga(source, url, url, dateAdded = 100), emptyList())
            }
            val from = manga("$key/source")
            val to = manga("$key/target")
            attachBridge(key, from.id)
            val before = MigrationMetadata.load(from.id)
            notes.setNote(from.id, "ch 12")
            check(before != MigrationMetadata.current(from.id))
            TakimiMetadataStore.setRating(from.id, 6)
            val initial = MigrationMetadata.current(from.id)
            TakimiScanEnhancer.setPresetForManga(from.id, ScanGpuPreset.WARM_PAPER)
            check(initial != MigrationMetadata.current(from.id))
            var entry = TakimiMigrationJournal.Entry(
                TakimiMigrationJournal.Identity(from.id, source, from.url),
                TakimiMigrationJournal.Identity(to.id, source, to.url),
                true, 0, from.dateAdded, true, operationId = "test-${step.name}",
                originalBridge = checkNotNull(bridges.getLinkForPrimary(from.id)),
                destinationFavoriteBefore = true, destinationDateAddedBefore = to.dateAdded, destinationDateAddedAfter = to.dateAdded,
            )
            check(journal.begin(entry))
            for (next in Stage.entries.drop(1).take(step.ordinal)) {
                entry = checkNotNull(journal.advance(entry, next))
                if (next == Stage.METADATA_SAVED) {
                    // The bridge file can commit before BRIDGE_SAVED reaches disk.
                    check(bridges.migratePrimaryMangaIdChecked(from.id, to.id, true, entry.originalBridge))
                }
            }
            val donor = manga("$key/donor")
            bridges.onBridgeChapterRead(chapter(donor.id))
            check(!bridges.registerBridge(to.id, donor.id, source, "fixture", donor.url, 11.0))
            check(notes.migrateMangaId(from.id, to.id, replace = false))
            notes.setNote(to.id, "ch 12\n\nmanual")
            check(notes.migrateMangaId(from.id, to.id, replace = false))
            if (step == Stage.BRIDGE_SAVED || step == Stage.ORIGINAL_REMOVED) {
                check(Injekt.get<UpdateManga>().await(MangaUpdate(id = from.id, favorite = false, dateAdded = 0L)))
            }
        }
        check(journal.pending().size == Stage.entries.size)
        // Simulate termination between the last journal write and SQL commit, both outcomes.
        for (scenario in revisionScenarios) {
            val key = "/verified/$scenario"
            val committed = scenario == "commit" || scenario == "stale-graph"
            for (url in listOf("$key/source", "$key/target")) {
                MangaRestorer(false).restore(BackupManga(source, url, url, dateAdded = 100), emptyList())
            }
            val from = manga("$key/source")
            val to = manga("$key/target")
            attachBridge(key, from.id)
            var entry = TakimiMigrationJournal.Entry(
                TakimiMigrationJournal.Identity(from.id, source, from.url),
                TakimiMigrationJournal.Identity(to.id, source, to.url),
                true, 0, from.dateAdded, true, operationId = "verified-$scenario",
                originalBridge = checkNotNull(bridges.getLinkForPrimary(from.id)),
                destinationFavoriteBefore = true, destinationDateAddedBefore = to.dateAdded, destinationDateAddedAfter = to.dateAdded,
                originalRevision = from.version,
            )
            check(journal.begin(entry))
            for (next in Stage.entries.drop(1).dropLast(1)) {
                val revision = to.version.takeIf { next == Stage.DESTINATION_SAVED }
                entry = checkNotNull(journal.advance(entry, next, revision))
                // An older graph backup can retain the original owner after SQL committed.
                if (next == Stage.METADATA_SAVED && scenario != "stale-graph") {
                    check(bridges.migratePrimaryMangaIdChecked(from.id, to.id, true, entry.originalBridge))
                }
            }
            bridges.onBridgeChapterRead(chapter(manga("$key/donor").id))
            if (scenario == "user-edit") {
                // Independent removal before our final transaction. Recovery must not re-add it.
                check(Injekt.get<UpdateManga>().awaitUpdateFavorite(from.id, false))
                continue
            }
            if (scenario == "destination-aba") {
                // The favorite flag and date are back to their staged values, but this is a later user edit.
                val update = Injekt.get<UpdateManga>()
                check(update.await(MangaUpdate(id = to.id, favorite = false, dateAdded = 0L)))
                check(update.await(MangaUpdate(id = to.id, favorite = true, dateAdded = to.dateAdded)))
                check(manga("$key/target").version == to.version + 2L)
                continue
            }
            val rollback = IllegalStateException("rollback fixture")
            val result = runCatching {
                Injekt.get<DatabaseHandler>().await(true) {
                    check(Injekt.get<UpdateManga>().await(MangaUpdate(id = from.id, favorite = false, dateAdded = 0L)))
                    checkNotNull(journal.advance(entry, Stage.ORIGINAL_REMOVED))
                    if (!committed) throw rollback
                }
            }
            check(if (committed) result.isSuccess else result.exceptionOrNull() is IllegalStateException)
            check(manga("$key/source").favorite == !committed)
            check(journal.pending().single { it.original.id == from.id }.stage == Stage.ORIGINAL_REMOVED)
        }
        check(journal.pending().size == Stage.entries.size + revisionScenarios.size)
        MigrationJournalInterruptions.seed(context.filesDir)
        // Leave real, incomplete AtomicFile writes across the workflow's force-stop.
        // Neither finishWrite nor failWrite runs, as when the process dies mid-write.
        for (name in listOf("migration_journal", "chapter_bridge")) {
            val file = java.io.File(context.filesDir, "takimisu_$name.json")
            val bytes = file.readBytes()
            check(bytes.size > 2)
            android.util.AtomicFile(file).startWrite().use { stream ->
                stream.write(bytes, 0, bytes.size / 2)
                stream.fd.sync()
            }
            check(java.io.File(file.path + ".new").length() == (bytes.size / 2).toLong())
        }
    }

    @Test
    fun recoverMigrationCheckpoints() = runBlocking<Unit> {
        MigrationJournalInterruptions.verify(context.filesDir)
        val useCase = Injekt.get<MigrateMangaUseCase>()
        repeat(2) {
            useCase.recoverInterruptedMigrations()
            val blocked = journal.pending()
            check(
                blocked.associate { it.operationId to it.stage } == mapOf(
                    "verified-user-edit" to Stage.BRIDGE_SAVED,
                    "verified-destination-aba" to Stage.BRIDGE_SAVED,
                    "verified-stale-graph" to Stage.ORIGINAL_REMOVED,
                ),
            )
            check(blocked.all { !journal.canStart(it.original.id, it.destination.id) })
            notes.ensureLoaded()
            for (scenario in revisionScenarios) {
                val retained = scenario == "rollback" || scenario == "destination-aba"
                check(manga("/verified/$scenario/source").favorite == retained)
                check(manga("/verified/$scenario/target").favorite)
                verifyBridge("/verified/$scenario", moved = scenario != "rollback" && scenario != "stale-graph")
            }
            for (step in Stage.entries) {
                val key = "/migration/${step.name}"
                val from = manga("$key/source")
                val to = manga("$key/target")
                check(to.favorite && from.favorite == (step != Stage.ORIGINAL_REMOVED))
                verifyBridge(key, moved = step == Stage.ORIGINAL_REMOVED)
                check(notes.notesMap.value[to.id] == "ch 12\n\nmanual")
                check(notes.notesMap.value[from.id] == "ch 12")
                check(TakimiMetadataStore.getRating(from.id) == 6)
                check(TakimiScanEnhancer.getPresetForManga(from.id) == ScanGpuPreset.WARM_PAPER)
            }
            check(bridges.exportLinksStrict().size == Stage.entries.size + revisionScenarios.size)
        }
    }
    // KMK <--
}
// KMK <--
