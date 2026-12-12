package eu.kanade.tachiyomi.r7a

import android.content.ContextWrapper
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import exh.source.MERGED_SOURCE_ID
import exh.source.TSUMINO_OLD_ID
import exh.source.TSUMINO_SOURCE_ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Date

// KMK -->
/** Only run on the disposable integration install. Each method has a distinct synthetic identity. */
class RestoreContractsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val db = Injekt.get<DatabaseHandler>()
    private val driver = Injekt.get<SqlDriver>()
    private val source = 7551234L

    private suspend fun title(url: String, id: Long = source) =
        checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, id))

    private suspend fun chapters(manga: Manga) = Injekt.get<GetChaptersByMangaId>().awaitStrict(manga.id)

    private suspend fun execute(sql: String) = db.await(true) { driver.execute(null, sql, 0).value }

    private suspend fun scalar(sql: String) = db.await {
        driver.executeQuery(null, sql, { rows ->
            check(rows.next().value)
            QueryResult.Value(checkNotNull(rows.getLong(0)))
        }, 0).value
    }

    private suspend fun import(row: BackupManga, sync: Boolean = false) = MangaRestorer(sync).restore(row, emptyList())

    @Test
    fun restoreEditAndExchange() = runBlocking {
        val url = "/edit"
        val release = BackupChapter(
            "/c", "first", read = true, bookmark = true, lastPageRead = 8, dateUpload = 75,
            chapterNumber = 1f, version = 3, memo = """{"note":"keep"}""".encodeToByteArray(),
        )
        val row = BackupManga(source, url, "fixture", chapters = listOf(release), version = 3)
        import(row)
        val owner = title(url)
        release.version = 9
        import(row)
        check(chapters(owner).single().version == 9L)
        row.chapters = listOf(BackupChapter("/c", "first", chapterNumber = 1f))
        import(row)
        val local = chapters(owner).single()
        check(local.bookmark && local.read && local.lastPageRead == 8L && local.version == 9L)
        check(local.dateUpload == 75L && "note" in local.memo)
        val before = title(url).version
        execute("UPDATE chapters SET last_page_read = 12 WHERE _id = ${local.id}")
        check(chapters(owner).single().version == 10L && title(url).version == before + 1)
        row.chapters.single().version = 13
        import(row, true)
        val reset = chapters(owner).single()
        check(!reset.read && !reset.bookmark && reset.lastPageRead == 0L && reset.version == 13L && reset.dateUpload == 75L)
        execute("UPDATE chapters SET bookmark = 1 WHERE _id = ${reset.id}")
        check(chapters(owner).single().version == 14L)
    }

    @Test
    fun interruptAndReenter() = runBlocking {
        withTimeout(45000) {
            val ready = CompletableDeferred<Unit>()
            val job = launch(Dispatchers.IO) {
                db.await(true) {
                    import(BackupManga(source, "/cancel", "rollback", chapters = listOf(BackupChapter("/c", "chapter"))))
                    ready.complete(Unit)
                    awaitCancellation()
                }
            }
            ready.await()
            job.cancelAndJoin()
            val counts = List(96) {
                async(Dispatchers.IO) {
                    db.await(true) {
                        db.await(true) { mangasQueries.countMangaByUrlAndSource("/cancel", source).executeAsOne() }
                    }
                }
            }.awaitAll()
            check(counts.all { it == 0L })
            import(BackupManga(source, "/cancel", "retry"))
            check(chapters(title("/cancel")).isEmpty())
        }
    }

    @Test
    fun legacyDuplicates() = runBlocking {
        val url = "/legacy"
        val first = BackupChapter("/shared", "A", bookmark = true)
        val second = BackupChapter("/shared", "B", read = true)
        val row = BackupManga(TSUMINO_OLD_ID, url, "legacy", chapters = listOf(first, second))
        import(row)
        val owner = title(url, TSUMINO_SOURCE_ID)
        val saved = MangaBackupCreator()(listOf(owner), BackupOptions()).single()
        check(saved.source == TSUMINO_SOURCE_ID)
        saved.chapters = saved.chapters.reversed()
        import(saved)
        import(row)
        val copies = chapters(owner)
        check(copies.size == 2 && copies.single { it.bookmark }.name == "A" && copies.single { it.read }.name == "B")
        execute(
            "INSERT INTO mangas(source,url,title,status,favorite,initialized,viewer,chapter_flags,cover_last_modified,date_added) " +
                "VALUES ($TSUMINO_SOURCE_ID,'/legacy','duplicate',0,1,0,0,0,0,0)",
        )
        check(runCatching { import(row) }.exceptionOrNull() is IllegalStateException)
        check(scalar("SELECT count(*) FROM mangas WHERE source = $TSUMINO_SOURCE_ID AND url = '/legacy'") == 2L)
        check(chapters(owner).size == 2)
    }

    @Test
    fun mergeOwnershipAndHistory() = runBlocking {
        val ref = BackupMergedMangaReference(false, true, 0, 0, false, "/parent", "/child", source)
        val parent = BackupManga(MERGED_SOURCE_ID, "/parent", "merge", mergedMangaReferences = listOf(ref))
        import(parent)
        val owner = title("/parent", MERGED_SOURCE_ID)
        val snapshot = MangaBackupCreator()(listOf(owner), BackupOptions()).single()
        check(snapshot.mergedMangaReferences.single().mangaSourceId == source)
        import(BackupManga(source + 1, "/child", "other"))
        import(snapshot)
        val where = "FROM merged WHERE merge_id = ${owner.id}"
        check(scalar("SELECT count(*) $where AND manga_id IS NULL") == 1L)
        import(BackupManga(source, "/child", "child"))
        import(snapshot)
        val child = title("/child")
        check(scalar("SELECT manga_id $where") == child.id)
        parent.mergedMangaReferences = listOf(ref, ref.copy(downloadChapters = true))
        check(runCatching { import(parent) }.exceptionOrNull() is IllegalStateException)
        check(scalar("SELECT count(*) $where") == 1L)
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        val row = BackupManga(source, "/child", "child", history = listOf(BackupHistory("/absent", 1000)))
        val failures = restorer.restore(Backup(listOf(row)), RestoreOptions(true, false, false, false, false, false), notifyCompletion = false)
        check(failures > 0 && restorer.diagnosticCounts()["library_history_chapter_missing"] == 1)
    }

    @Test
    fun concurrentFavoriteEvents() = runBlocking {
        val url = "/race"
        fun event(time: Long?, add: Boolean) = BackupManga(source, url, "race", favorite = add, favoriteModifiedAt = time)
        suspend fun remove(expected: Manga, time: Long?) = db.await(true) {
            applyRemoteRemoval(expected, title(url), event(time, false))
        }
        import(event(100, true), true)
        val base = title(url)
        remove(base, null)
        check(title(url).favorite)
        check(runCatching { remove(base, 100) }.isFailure)
        val sent = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val delayed = async(Dispatchers.IO) {
            val snapshot = title(url)
            sent.complete(Unit)
            resume.await()
            runCatching { remove(snapshot, 500) }.exceptionOrNull()
        }
        sent.await()
        remove(base, 200)
        check(!title(url).favorite && title(url).favoriteModifiedAt == 200L)
        val earlier = title(url)
        remove(earlier, 250)
        remove(title(url), 210)
        check(title(url).favoriteModifiedAt == 250L && title(url).version == earlier.version)
        for (time in listOf(null, 100L, 200L, 225L, 250L)) {
            check(runCatching { import(event(time, true), true) }.isFailure)
            check(!title(url).favorite)
        }
        import(event(300, true), true)
        resume.complete(Unit)
        check(delayed.await() is IllegalStateException)
        val current = title(url)
        check(current.favorite && current.favoriteModifiedAt == 300L)
        remove(current, 500)
        val removed = title(url)
        execute("UPDATE mangas SET description = 'edit' WHERE _id = ${removed.id}")
        check(title(url).version == removed.version + 1 && !title(url).favorite)
    }

    @Test
    fun historyReplayAndReset() = runBlocking {
        val url = "/history"
        val row = BackupManga(source, url, "sessions", chapters = listOf(BackupChapter("/a", "A"), BackupChapter("/b", "B")))
        import(row)
        val owner = title(url)
        val (a, b) = chapters(owner).sortedBy { it.url }
        val repo = HistoryRepositoryImpl(db)
        val session = HistoryUpdate(a.id, Date(5000), 123, "stable")
        List(6) { async(Dispatchers.IO) { repo.recordReadingSession(session) } }.awaitAll()
        check(runCatching { repo.recordReadingSession(session.copy(chapterId = b.id)) }.isFailure)
        val exported = MangaBackupCreator()(listOf(owner), BackupOptions()).single()
        repeat(2) { import(exported) }
        check(repo.getReadingSessions(setOf(owner.id)).single() == session)
        repo.copyReadTimestamps(listOf(session.copy(chapterId = b.id)))
        check(scalar("SELECT time_read FROM history WHERE chapter_id = ${b.id}") == 0L)
        check(scalar("SELECT time_read FROM history WHERE chapter_id = ${a.id}") == 123L)
        repo.resetHistoryByMangaIds(listOf(owner.id))
        check(repo.getReadingSessions(setOf(owner.id)).isEmpty())
        check(scalar("SELECT count(*) FROM history WHERE chapter_id IN (${a.id},${b.id}) AND last_read > 0") == 0L)
        check(scalar("SELECT time_read FROM history WHERE chapter_id = ${a.id}") == 123L)
        repo.recordReadingSession(session.copy(sessionId = "new", readAt = Date(8000)))
        check(repo.getReadingSessions(setOf(owner.id)).single().sessionId == "new")
    }

    private val editsRoot get() = File(context.cacheDir, "atomic-edit")
    private fun edits() = CustomMangaRepositoryImpl(
        object : ContextWrapper(context) {
            override fun getExternalFilesDir(type: String?): File = editsRoot
        },
    )

    @Test
    fun seedDurableEdits() = runBlocking {
        check(editsRoot.mkdirs())
        val repo = edits()
        val edit = CustomMangaInfo(1, "first")
        repo.set(edit)
        val outcomes = List(12) { index ->
            async(Dispatchers.IO) { repo.compareAndSet(edit, edit.copy(title = "edit-$index")) }
        }.awaitAll()
        check(outcomes.count { it } == 1)
        val winner = repo.getStrict(1)
        check(winner != null && winner == edits().getStrict(1))
        File(editsRoot, "edits.json").copyTo(File(editsRoot, "edits.json.bak"))
        File(editsRoot, "edits.json").writeText("incomplete")
        File(editsRoot, "edits.json.new").writeText("interrupted")
    }

    @Test
    fun recoverDurableEdits() {
        val repo = edits()
        val winner = checkNotNull(repo.getStrict(1))
        check(winner.title?.startsWith("edit-") == true)
        val pending = File(editsRoot, "edits.json.new")
        check(pending.mkdir())
        check(runCatching { repo.set(winner.copy(title = "fail")) }.isFailure)
        check(repo.get(1) == winner)
        check(pending.delete())
        check(edits().getStrict(1) == winner)
        repo.set(CustomMangaInfo(1, null))
        check(edits().getStrict(1) == null)
        val file = File(editsRoot, "edits.json")
        file.writeText("broken")
        val corrupt = edits()
        check(runCatching { corrupt.set(winner) }.isFailure && file.readText() == "broken")
    }

    @Test
    fun seedNativeRotation() = runBlocking {
        val url = "/archive"
        val row = BackupManga(
            source,
            url,
            "rotation",
            chapters = listOf(BackupChapter("/c", "first", bookmark = true)),
            history = listOf(BackupHistory("/c", 50000, 200)),
        )
        import(row)
        val owner = title(url)
        val creator = MangaBackupCreator()
        repeat(32) { bits ->
            val options = BackupOptions(
                chapters = bits and 1 != 0,
                history = bits and 2 != 0,
                tracking = bits and 4 != 0,
                categories = bits and 8 != 0,
                customInfo = bits and 16 != 0,
            )
            val saved = creator(listOf(owner, owner), options).single()
            check(saved.chapters.isNotEmpty() == options.chapters && saved.history.isNotEmpty() == options.history)
        }
        execute("UPDATE mangas SET url = '/changed' WHERE _id = ${owner.id}")
        check(runCatching { creator(listOf(owner), BackupOptions()) }.isFailure)
        execute("UPDATE mangas SET url = '/archive' WHERE _id = ${owner.id}")
        val dir = File(context.filesDir, "rotation")
        check(dir.mkdirs())
        val manual = File(dir, "manual.tachibk")
        check(manual.createNewFile())
        BackupCreator(context, false).backup(Uri.fromFile(manual), BackupOptions())
        val bytes = manual.readBytes()
        check(runCatching { BackupCreator(context, false).backup(Uri.fromFile(manual), BackupOptions()) }.isFailure)
        check(bytes.contentEquals(manual.readBytes()))
        manual.copyTo(File(dir, "${context.packageName}_2020-05-01_00-00.tachibk")).setLastModified(100000)
        File(dir, "${context.packageName}_2020-05-02_00-00.tachibk").writeBytes(bytes.copyOf(bytes.size / 2))
    }

    @Test
    fun verifyNativeRotation() = runBlocking {
        val dir = File(context.filesDir, "rotation")
        val decoder = BackupDecoder(context)
        val previous = File(dir, "manual.tachibk")
        val old = previous.readBytes()
        val creator = BackupCreator(context, true)
        val paths = List(6) { creator.backup(Uri.fromFile(dir), BackupOptions()) }
        check(paths.distinct().size == paths.size)
        check(previous.readBytes().contentEquals(old))
        val copies = dir.listFiles().orEmpty().filter { it != previous && runCatching { decoder.decode(Uri.fromFile(it)) }.isSuccess }
        check(copies.size == 4)
        check(copies.none { it.name.contains("2020-05") })
        val saved = decoder.decode(Uri.parse(paths.last()))
        val restored = saved.backupManga.single { it.url == "/archive" }
        check(restored.history.single().readDuration == 200L && restored.chapters.single().bookmark)
        val id = title("/archive").id
        execute("DELETE FROM mangas WHERE _id = $id")
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        check(restorer.restore(saved, RestoreOptions(), notifyCompletion = false) == 0)
        check(chapters(title("/archive")).single().bookmark)
    }
}
// KMK <--
