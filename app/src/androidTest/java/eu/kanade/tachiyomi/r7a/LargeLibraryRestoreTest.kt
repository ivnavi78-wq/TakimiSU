package eu.kanade.tachiyomi.r7a

import android.net.Uri
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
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
import org.junit.Test
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetLibraryManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID

// KMK -->
/** Only for an empty, disposable AVD. Leave the restored library available for inspection. */
class LargeLibraryRestoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Injekt.get<DatabaseHandler>()
    private val driver = Injekt.get<SqlDriver>()

    @Test
    fun restoreLargeLibrary() = runBlocking<Unit> {
        check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk"))
        val start = SystemClock.elapsedRealtime()
        Log.i(TAG, "start titles=$TITLES chapters=$CHAPTERS heap_limit_kib=${Runtime.getRuntime().maxMemory() / 1024}")
        RestoreMutationGate.mutex.withLock {
            requireEmptyLibrary()
            val file = File.createTempFile("r9-", ".tachibk", context.filesDir)
            try {
                stage("seed") { seed() }
                val uri = Uri.fromFile(file)
                stage("export") {
                    val creator = BackupCreator(context, false)
                    creator.backup(uri, BackupOptions())
                    check(creator.unconfirmedFrozenCount == 0)
                    file.inputStream().use { check(it.read() == 0x1f && it.read() == 0x8b) }
                }
                Log.i(TAG, "archive_bytes=${file.length()}")
                roundTrip(uri)
                stage("verify_library") { verifyLibrary() }
                Log.i(
                    TAG,
                    "PASS titles=$TITLES chapters=$CHAPTERS history=$TITLES archive_bytes=${file.length()} " +
                        "elapsed_ms=${SystemClock.elapsedRealtime() - start}",
                )
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun roundTrip(uri: Uri) {
        // Use the same private handoff and decoder as a newly scheduled BackupRestoreJob.
        // Keep only one 450k-chapter object graph alive during archive verification and restore.
        val store = RestoreInputStore(context)
        val id = UUID.randomUUID()
        stage("stage_input") { store.stage(id, uri) }
        val backup = try {
            Log.i(TAG, "payload_bytes=${store.file(id).length()}")
            stage("decode") {
                val caller = currentCoroutineContext()
                BackupDecoder(context).decodeStaged(id, caller::ensureActive)
            }
        } finally {
            store.file(id).delete()
        }
        stage("verify_archive") { verifyArchive(backup) }
        stage("clear_seed") {
            db.await(true) {
                execute("DELETE FROM mangas WHERE source=$SOURCE AND _id BETWEEN $FIRST_ID AND ${FIRST_ID + TITLES - 1}")
                execute("DELETE FROM categories WHERE _id=991 AND name='$SHELF'")
            }
            requireEmptyLibrary()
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

    private suspend fun requireEmptyLibrary() {
        for (table in listOf("mangas", "chapters", "history", "mangas_categories")) {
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
        val seen = BooleanArray(TITLES)
        val chapters = Injekt.get<GetChaptersByMangaId>()
        for (item in Injekt.get<GetLibraryManga>().await()) {
            val manga = item.manga
            val i = takeTitle(manga.url, seen)
            check(manga.id < FIRST_ID && manga.source == SOURCE && manga.favorite)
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
        const val TITLES = 1_805
        const val CHAPTERS = 450_000L
        const val SOURCE = 7_812_345L
        const val FIRST_ID = 900_001L
        const val TIME = 1_700_000_000_000L
        const val SHELF = "R9 Library"
    }
}
// KMK <--
