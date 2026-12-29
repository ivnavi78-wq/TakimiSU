package eu.kanade.tachiyomi.r7a

import android.content.ContextWrapper
import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupMemoryLimitException
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.NativeBackupReader
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.source
import org.junit.Test
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID
import java.util.zip.GZIPOutputStream

// KMK -->
/** Only for an empty, disposable AVD. Leave the restored library available for inspection. */
class LargeLibraryRestoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Injekt.get<DatabaseHandler>()
    private val driver = Injekt.get<SqlDriver>()

    // The probe is not WorkManager-owned. Keep it out of the production orphan sweeper.
    private val probeContext = object : ContextWrapper(context) {
        override fun getNoBackupFilesDir() = File(context.noBackupFilesDir, "scale-probe")
    }
    private val store = RestoreInputStore(probeContext)
    private val checkpoint = File(context.filesDir, "scale-checkpoint")
    private val archive get() = File(checkNotNull(context.getExternalFilesDir(null)), "scale.tachibk")
    private val preference get() = Injekt.get<PreferenceStore>().getString("r9_restore_probe")

    private fun persistFixtureSetting(value: String) {
        val setting = preference
        check(setting is AndroidPreference<String> && setting.setCommitted(value))
        check(setting.get() == value)
    }

    @Test
    fun seedLargeArchive() = runBlocking<Unit> {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"))
        RestoreMutationGate.mutex.withLock {
            requireEmptyLibrary()
            stage("single_field_limit") { verifySingleFieldBudget() }
            stage("chapter_object_limit") { verifyChapterObjectBudget() }
            val file = archive
            check(file.createNewFile())
            val start = SystemClock.elapsedRealtime()
            stage("seed") {
                seed()
                persistFixtureSetting("from-archive")
                Injekt.get<SetCustomMangaInfo>().awaitReady()
                Injekt.get<SetCustomMangaInfo>().set(CustomMangaInfo(EDIT_ID, null, description = "external edit"))
            }
            val uri = Uri.fromFile(file)
            stage("export") {
                val creator = BackupCreator(context, false)
                creator.backup(uri, BackupOptions())
                check(creator.unconfirmedFrozenCount == 0)
                file.inputStream().use { check(it.read() == 0x1f && it.read() == 0x8b) }
            }
            val id = UUID.randomUUID()
            val digest = stage("stage_input") { store.stage(id, uri) }
            Log.i(TAG, "archive_bytes=" + file.length() + " payload_bytes=" + store.file(id).length())
            val backup = stage("decode") {
                val caller = currentCoroutineContext()
                BackupDecoder(probeContext).decodeStaged(id, digest, caller::ensureActive)
            }
            stage("verify_archive") {
                verifyArchive(backup)
                val captured = backup.backupPreferences.single { it.key == preference.key() }
                check((captured.value as eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue).value == "from-archive")
                check(backup.backupManga.single { it.url == "/r9/" + (TITLES - 1) }.customDescription == "external edit")
            }
            stage("clear_seed") {
                db.await(true) {
                    execute("DELETE FROM mangas WHERE source=$SOURCE AND _id BETWEEN $FIRST_ID AND " + EDIT_ID)
                    execute("DELETE FROM categories WHERE _id=991 AND name='$SHELF'")
                }
                requireEmptyLibrary()
                persistFixtureSetting("changed-after-export")
            }
            stage("restore_categories") {
                val stop = CancellationException("Interrupt on the first library transaction")
                val gate = MangaRestorer(beforeRestore = { _, _ -> throw stop })
                val restorer = BackupRestorer(context, BackupNotifier(context), false, mangaRestorer = gate)
                val interrupted = runCatching { restorer.restore(backup, RestoreOptions(), notifyCompletion = false) }
                check(interrupted.exceptionOrNull() is CancellationException && restorer.stage == "library")
                check(scalar("SELECT count(*) FROM categories WHERE name='$SHELF'") == 1L)
                check(scalar("SELECT count(*) FROM mangas") == 0L)
                check(preference.get() == "changed-after-export")
            }
            // Remove the original grant target. Only the private handoff survives the process stop.
            checkpoint.writeText(listOf(id, digest, start, file.length(), android.os.Process.myPid()).joinToString("\n"))
            check(file.delete())
            Log.i(TAG, "CHECKPOINT categories=1 titles=0")
        }
    }

    @Test
    fun restoreLargeLibrary() = runBlocking<Unit> {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"))
        Log.i(TAG, "start titles=$TITLES chapters=$CHAPTERS heap_limit_kib=" + Runtime.getRuntime().maxMemory() / 1024)
        check(checkpoint.isFile) { "Missing archive checkpoint after process death" }
        val (rawId, digest, start, archiveSize, pid) = checkpoint.readLines()
        check(pid.toInt() != android.os.Process.myPid())
        val id = UUID.fromString(rawId)
        RestoreMutationGate.mutex.withLock {
            check(!archive.exists())
            check(preference.get() == "changed-after-export")
            check(scalar("SELECT count(*) FROM categories WHERE name='$SHELF'") == 1L)
            check(scalar("SELECT count(*) FROM mangas") == 0L)
            val shelf = scalar("SELECT _id FROM categories WHERE name='$SHELF'")
            try {
                restoreCheckpoint(id, digest)
                stage("verify_library") {
                    check(preference.get() == "from-archive")
                    check(scalar("SELECT count(*) FROM categories WHERE name='$SHELF' AND _id=$shelf") == 1L)
                    verifyLibrary()
                }
                Log.i(
                    TAG,
                    "PASS titles=$TITLES chapters=$CHAPTERS history=$TITLES archive_bytes=$archiveSize " +
                        "elapsed_ms=" + (SystemClock.elapsedRealtime() - start.toLong()) + " process_restart=true",
                )
            } finally {
                store.file(id).delete()
                checkpoint.delete()
            }
        }
    }

    @Test
    fun verifyCommittedLibrary() = runBlocking<Unit> {
        check(preference.get() == "from-archive")
        val shelf = scalar("SELECT _id FROM categories WHERE name='$SHELF'")
        stage("verify_after_restart") { verifyLibrary() }
        check(shelf > 0L && !checkpoint.exists())
    }

    private suspend fun restoreCheckpoint(id: UUID, digest: String) {
        val backup = stage("decode_restart") {
            val caller = currentCoroutineContext()
            BackupDecoder(probeContext).decodeStaged(id, digest, caller::ensureActive)
        }
        stage("restore") {
            val restorer = BackupRestorer(context, BackupNotifier(context), false)
            val errors = restorer.restore(backup, RestoreOptions(), notifyCompletion = false)
            val counts = restorer.diagnosticCounts()
            Log.i(TAG, "restore_counts=$counts")
            check(errors == 0 && counts["errors_total"] == 0)
            check(counts["favorites_attempted"] == TITLES && counts["favorites_restored"] == TITLES)
            check(restorer.omittedFrozen == 0)
        }
    }

    // KMK -->
    /** Same 31,500,011-byte file, but very different numbers of nested objects. */
    private fun verifyChapterObjectBudget() {
        val parser = Injekt.get<ProtoBuf>()
        val file = File.createTempFile("chapter-density-", ".proto", context.cacheDir)
        try {
            for ((count, width) in listOf(700_000 to 32, 250_000 to 113)) {
                val row = byteArrayOf(0x82.toByte(), 1, (10 + width).toByte(), 10, 6) +
                    "/00000".toByteArray() + byteArrayOf(18, width.toByte()) + ByteArray(width) { 65 }
                file.outputStream().buffered().use { output ->
                    output.write(10)
                    var size = 6 + count * row.size
                    while (size >= 128) {
                        output.write((size and 127) or 128)
                        size = size ushr 7
                    }
                    output.write(size)
                    output.write(byteArrayOf(8, 1, 18, 2, 47, 65))
                    repeat(count) { index ->
                        var value = index
                        repeat(6) { digit ->
                            row[10 - digit] = (48 + value % 10).toByte()
                            value /= 10
                        }
                        output.write(row)
                    }
                }
                check(file.length() == 31_500_011L)
                for (staged in listOf(true, false)) {
                    file.source().buffer().use { source ->
                        fun decode() = NativeBackupReader.decode(
                            source,
                            parser,
                            stagedSize = if (staged) file.length() else null,
                            heapBudgetBytes = 128L * 1024 * 1024,
                        )
                        if (count == 700_000) {
                            check(runCatching { decode() }.exceptionOrNull() is BackupMemoryLimitException)
                        } else {
                            val chapters = decode().backupManga.single().chapters
                            check(chapters.size == count && chapters.first().url == "000000" && chapters.last().url == "249999")
                            check(chapters.last().name == "A".repeat(width))
                        }
                    }
                }
            }
            Log.i(TAG, "equal_bytes=31500011 accepted=250000 rejected=700000 staged_and_provider=true")
        } finally {
            file.delete()
        }
    }
    // KMK <--

    /** An actual metadata-first gzip with one title whose notes fill the entire remaining budget. */
    private suspend fun verifySingleFieldBudget() {
        val parser = Injekt.get<ProtoBuf>()
        val metadata = parser.encodeToByteArray(Backup.serializer(), Backup(emptyList(), listOf(BackupCategory("old", 1))))
        val file = File.createTempFile("near-limit-", ".tachibk", context.cacheDir)
        val id = UUID.randomUUID()
        val limit = BoundedBackupPayload.MAX_BYTES
        val budget = minOf(Runtime.getRuntime().maxMemory(), 192L * 1024 * 1024)
        try {
            GZIPOutputStream(file.outputStream()).use { output ->
                fun varint(value: Long) {
                    var n = value
                    while (n >= 128L) {
                        output.write((n.toInt() and 127) or 128)
                        n = n ushr 7
                    }
                    output.write(n.toInt())
                }
                output.write(metadata)
                val body = limit - metadata.size - 5L // field 1 and a four-byte size
                output.write(10)
                varint(body)
                output.write(byteArrayOf(8, 1, 18, 1, 47)) // source and URL
                varint(110L * 8L + 2L) // notes
                var remaining = body - 11L
                varint(remaining)
                val chunk = ByteArray(8192) { 97 }
                while (remaining > 0) {
                    val n = minOf(remaining, chunk.size.toLong()).toInt()
                    output.write(chunk, 0, n)
                    remaining -= n
                }
            }
            store.stage(id, Uri.fromFile(file))
            check(store.file(id).length() == limit)
            for (staged in listOf(false, true)) {
                val input = if (staged) store.file(id).source() else file.source().gzip()
                val failure = input.buffer().use {
                    runCatching {
                        NativeBackupReader.decode(it, parser, stagedSize = if (staged) limit else null, heapBudgetBytes = budget)
                    }.exceptionOrNull()
                }
                check(failure is BackupMemoryLimitException)
            }
            Log.i(TAG, "near_limit_bytes=$limit heap_budget_bytes=$budget rejected_before_allocation=true")
        } finally {
            store.file(id).delete()
            file.delete()
        }
    }

    private suspend fun requireEmptyLibrary() {
        for (table in listOf("mangas", "chapters", "history", "mangas_categories", "category_link_state", "track_link_state")) {
            check(scalar("SELECT count(*) FROM $table") == 0L) { "Expected empty $table" }
        }
        check(scalar("SELECT count(*) FROM categories WHERE _id <> 0") == 0L)
    }

    private suspend fun seed() {
        db.await(true) {
            execute("INSERT INTO categories(_id,name,sort,flags,manga_order) VALUES(991,'$SHELF',1,0,'')")
            repeat(TITLES) { i ->
                val id = FIRST_ID + i
                val size = chapterCount(i)
                execute(
                    """
                    INSERT INTO mangas(_id,source,url,title,status,favorite,initialized,viewer,chapter_flags,
                                       cover_last_modified,date_added,notes)
                    VALUES($id,$SOURCE,'/r9/$i','Тайтл $i',1,1,1,0,0,0,${TIME + i},'Note $i')
                    """.trimIndent(),
                )
                execute(
                    """
                    WITH RECURSIVE pages(n) AS (VALUES(1) UNION ALL SELECT n+1 FROM pages WHERE n<$size)
                    INSERT INTO chapters(manga_id,url,name,scanlator,read,bookmark,last_page_read,
                                         chapter_number,source_order,date_fetch,date_upload)
                    SELECT $id,'/r9/$i/chapter/'||n,'Chapter '||n,'Team ${i % 7}',n<=${size * 2 / 3},n=1,
                           CASE WHEN n=$size THEN ${1 + i % 35} ELSE 0 END,n,$size-n,$TIME+n,$TIME+n-1000
                    FROM pages
                    """.trimIndent(),
                )
            }
            execute("INSERT INTO mangas_categories(manga_id,category_id) SELECT _id,991 FROM mangas WHERE source=$SOURCE")
            // Alternate edited and legacy rows in every export batch. Restored manga and category IDs differ.
            val edited = "FROM mangas WHERE source=$SOURCE AND (date_added-$TIME)%2=0"
            execute("INSERT INTO category_link_state(manga_id,category_id,revision,removed) SELECT _id,991,3,0 $edited")
            execute("INSERT INTO track_link_state(manga_id,sync_id,remote_id,revision,removed) SELECT _id,99999,_id,4,1 $edited")
            execute(
                """
                INSERT INTO history(chapter_id,last_read,time_read)
                SELECT c._id,m.date_added+10000,37000 FROM chapters c JOIN mangas m ON c.manga_id=m._id
                WHERE m.source=$SOURCE AND c.source_order=0
                """.trimIndent(),
            )
        }
        check(scalar("SELECT count(*) FROM chapters") == CHAPTERS)
        check(scalar("SELECT count(*) FROM history") == TITLES.toLong())
    }

    private fun verifyArchive(backup: Backup) {
        check(backup.backupCategories.single { it.name == SHELF }.order == 1L)
        val seen = BooleanArray(TITLES)
        for (manga in backup.backupManga) {
            val i = takeTitle(manga.url, seen)
            check(manga.source == SOURCE && manga.favorite && manga.title == "Тайтл $i")
            check(manga.notes == "Note $i" && manga.dateAdded == TIME + i)
            check(manga.categories.single() == 1L)
            if (i % 2 == 0) {
                check(manga.categoryLinks.single() == BackupCategoryLink(1, 3, false))
                check(manga.trackLinks.single() == BackupTrackLink(99999, FIRST_ID + i, 4, true))
            } else {
                check(manga.categoryLinks.isEmpty() && manga.trackLinks.isEmpty())
            }
            val history = manga.history.single()
            check(history.url == "/r9/$i/chapter/${chapterCount(i)}")
            check(history.lastRead == TIME + i + 10000 && history.readDuration == 37000L)
            verifyChapters(i, manga.chapters) { it.toChapterImpl() }
        }
        check(seen.all { it })
    }

    private suspend fun verifyLibrary() {
        check(scalar("SELECT count(*) FROM mangas") == TITLES.toLong())
        check(scalar("SELECT count(*) FROM chapters") == CHAPTERS)
        check(scalar("SELECT count(*) FROM history") == TITLES.toLong())
        check(scalar("SELECT count(*) FROM pragma_foreign_key_check") == 0L)
        check(
            scalar(
                """
                SELECT count(*) FROM history h JOIN chapters c ON h.chapter_id=c._id
                JOIN mangas m ON m._id=c.manga_id
                WHERE c.source_order=0 AND h.last_read=m.date_added+10000 AND h.time_read=37000
                """.trimIndent(),
            ) == TITLES.toLong(),
        )
        val shelf = scalar("SELECT _id FROM categories WHERE name='$SHELF'")
        val edited = (TITLES + 1) / 2L
        check(scalar("SELECT count(*) FROM category_link_state") == edited)
        check(scalar("SELECT count(*) FROM track_link_state") == edited)
        check(
            scalar(
                """
                SELECT count(*) FROM mangas m
                JOIN category_link_state c ON c.manga_id=m._id
                JOIN track_link_state t ON t.manga_id=m._id
                WHERE (m.date_added-$TIME)%2=0 AND c.category_id=$shelf AND c.revision=3 AND c.removed=0
                  AND t.sync_id=99999 AND t.remote_id=m.date_added-$TIME+$FIRST_ID AND t.revision=4 AND t.removed=1
                """.trimIndent(),
            ) == edited,
        )
        val seen = BooleanArray(TITLES)
        val chapters = Injekt.get<GetChaptersByMangaId>()
        for (item in Injekt.get<GetLibraryManga>().await()) {
            val manga = item.manga
            val i = takeTitle(manga.url, seen)
            check(manga.id > EDIT_ID && manga.source == SOURCE && manga.favorite)
            if (i == TITLES - 1) {
                check(Injekt.get<GetCustomMangaInfo>().getStrict(manga.id)?.description == "external edit")
            }
            check(manga.title == "Тайтл $i" && manga.notes == "Note $i" && manga.dateAdded == TIME + i)
            check(item.categories.single() == shelf && item.lastRead == TIME + i + 10000)
            check(item.totalChapters == chapterCount(i).toLong())
            check(item.bookmarkCount == 1L && item.readCount == item.totalChapters * 2 / 3)
            verifyChapters(i, chapters.awaitStrict(manga.id, applyFilter = false)) {
                check(it.mangaId == manga.id)
                it
            }
        }
        check(seen.all { it })
    }

    private fun takeTitle(url: String, seen: BooleanArray): Int {
        val i = url.removePrefix("/r9/").toInt()
        check(i in seen.indices && !seen[i] && url == "/r9/$i") { "Unexpected or repeated title $url" }
        seen[i] = true
        return i
    }

    private inline fun <T> verifyChapters(i: Int, chapters: List<T>, chapter: (T) -> Chapter) {
        val size = chapterCount(i)
        check(chapters.size == size) { "Title $i expected $size chapters, got ${chapters.size}" }
        val seen = BooleanArray(size + 1)
        for (row in chapters) {
            val c = chapter(row)
            val n = c.chapterNumber.toInt()
            check(n in 1..size && !seen[n] && c.chapterNumber == n.toDouble()) { "Bad chapter ${c.url}" }
            seen[n] = true
            check(c.url == "/r9/$i/chapter/$n" && c.name == "Chapter $n" && c.scanlator == "Team ${i % 7}")
            check(c.sourceOrder == (size - n).toLong() && c.dateFetch == TIME + n && c.dateUpload == TIME + n - 1000)
            check(c.read == (n <= size * 2 / 3) && c.bookmark == (n == 1))
            check(c.lastPageRead == if (n == size) 1L + i % 35 else 0L)
        }
    }

    private fun chapterCount(i: Int): Int {
        fun extra(n: Long) = (CHAPTERS - TITLES) * n * n / (TITLES.toLong() * TITLES)
        return (1 + extra(i + 1L) - extra(i.toLong())).toInt()
    }

    private fun execute(sql: String) {
        driver.execute(null, sql, 0).value
    }

    private suspend fun scalar(sql: String) = db.await {
        driver.executeQuery(null, sql, { rows ->
            check(rows.next().value)
            QueryResult.Value(checkNotNull(rows.getLong(0)))
        }, 0).value
    }

    private suspend fun <T> stage(name: String, action: suspend () -> T): T = coroutineScope {
        Log.i(TAG, "begin=$name")
        val start = SystemClock.elapsedRealtime()
        val runtime = Runtime.getRuntime()
        fun heap() = (runtime.totalMemory() - runtime.freeMemory()) / 1024
        var peak = heap()
        val sampler = launch(Dispatchers.Default) {
            while (isActive) {
                peak = maxOf(peak, heap())
                delay(50)
            }
        }
        try {
            action()
        } finally {
            sampler.cancelAndJoin()
            Log.i(
                TAG,
                "stage=$name elapsed_ms=${SystemClock.elapsedRealtime() - start} " +
                    "heap_sample_max_kib=${maxOf(peak, heap())} pss_end_kib=${Debug.getPss()}",
            )
        }
    }

    private companion object {
        const val TAG = "R9-large"
        const val TITLES = 1_813
        const val CHAPTERS = 450_000L
        const val SOURCE = 7_812_345L
        const val FIRST_ID = 900_001L
        const val EDIT_ID = FIRST_ID + TITLES - 1L
        const val TIME = 1_700_000_000_000L
        const val SHELF = "R9 Library"
    }
}
// KMK <--
