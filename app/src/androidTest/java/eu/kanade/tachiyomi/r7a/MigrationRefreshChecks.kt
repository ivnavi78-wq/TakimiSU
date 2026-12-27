package eu.kanade.tachiyomi.r7a

import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.source.online.all.MergedSource
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import mihon.domain.source.interactor.UpdateMangaFromRemote
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// KMK -->
/** Extra assertions for the isolated approvedChapterTransfer installation. */
internal class MigrationRefreshChecks {
    private val db = Injekt.get<DatabaseHandler>()
    private val driver = Injekt.get<SqlDriver>()
    private val chapters = Injekt.get<ChapterRepository>()
    private val getManga = Injekt.get<GetMangaByUrlAndSourceId>()

    private suspend fun execute(sql: String) = db.await(true) { driver.execute(null, sql, 0).value }

    private suspend fun scalar(sql: String) = db.await {
        driver.executeQuery(null, sql, { rows ->
            check(rows.next().value)
            QueryResult.Value(checkNotNull(rows.getLong(0)))
        }, 0).value
    }

    private suspend fun restore(row: BackupManga): Manga {
        MangaRestorer(false).restore(row, emptyList())
        return checkNotNull(getManga.await(row.url, row.source))
    }

    suspend fun verify(registry: MutableStateFlow<Map<Long, Source>>) {
        checkHistoryTransaction()
        checkMergedRefresh(registry)
    }

    private suspend fun checkHistoryTransaction() {
        val chapter = BackupChapter("/first", "Chapter 1", "Team", dateUpload = 1000, chapterNumber = 1f)
        val manga = restore(BackupManga(7812345, "/history-refresh", "History", chapters = listOf(chapter)))
        suspend fun current() = chapters.getChapterByMangaId(manga.id)
        val snapshot = current()
        val original = snapshot.single()
        val replacement = original.copy(id = -1, url = "/replacement")
        suspend fun refresh(
            owner: Manga = manga,
            expected: List<Chapter> = snapshot,
            added: List<Chapter> = listOf(replacement),
        ) = chapters.applySourceRefresh(owner, expected, listOf(original.id), added, emptyList())

        // A reader wrote after the source snapshot. History and sessions must move together.
        execute("INSERT INTO history(chapter_id,last_read,time_read) VALUES (${original.id},5000,75)")
        execute("INSERT INTO reading_sessions(chapter_id,session_id,ended_at_millis,duration_millis) VALUES (${original.id},'move-session',5000,75)")
        suspend fun assertHistory(id: Long) {
            check(scalar("SELECT count(*) FROM history WHERE chapter_id=$id AND last_read=5000 AND time_read=75") == 1L)
            check(scalar("SELECT chapter_id FROM reading_sessions WHERE session_id='move-session'") == id)
        }
        val ownerFailure = runCatching { refresh(owner = manga.copy(url = "/changed")) }.exceptionOrNull()
        check(ownerFailure is IllegalStateException && ownerFailure.message == "Chapter refresh owner changed")
        execute(
            "CREATE TRIGGER abort_chapter_removal BEFORE DELETE ON chapters " +
                "WHEN old._id = ${original.id} BEGIN SELECT RAISE(ABORT, 'fail after history move'); END",
        )
        try {
            check(runCatching { refresh() }.isFailure)
        } finally {
            execute("DROP TRIGGER abort_chapter_removal")
        }
        check(current() == snapshot)
        assertHistory(original.id)

        val cancelled = runCatching {
            db.await<Unit>(true) {
                check(refresh().single().id != original.id)
                throw CancellationException("Interrupted before commit")
            }
        }.exceptionOrNull()
        check(cancelled is CancellationException)
        check(current() == snapshot)
        assertHistory(original.id)

        val inserted = refresh().single()
        check(current().single().id == inserted.id && inserted.id != original.id)
        assertHistory(inserted.id)
        check(scalar("SELECT count(*) FROM history WHERE chapter_id=${original.id}") == 0L)

        // Several new URLs with the same release metadata are not a proof of equivalence.
        val live = current()
        chapters.applySourceRefresh(
            manga,
            live,
            listOf(inserted.id),
            listOf(replacement.copy(url = "/a"), replacement.copy(url = "/b")),
            emptyList(),
        )
        check(current().map { it.url }.toSet() == setOf("/replacement", "/a", "/b"))
        assertHistory(inserted.id)
        val stale = current()
        chapters.update(ChapterUpdate(inserted.id, bookmark = true))
        val rejected = runCatching {
            chapters.applySourceRefresh(manga, stale, listOf(inserted.id), emptyList(), emptyList())
        }.exceptionOrNull()
        check(rejected is IllegalStateException && rejected.message == "Chapter snapshot changed during refresh")
        check(current().single { it.id == inserted.id }.bookmark)
        assertHistory(inserted.id)
    }

    private suspend fun checkMergedRefresh(registry: MutableStateFlow<Map<Long, Source>>) {
        val entered = CompletableDeferred<Unit>()
        val childSource = object : HttpSource() {
            override val name = "Merge refresh fixture"
            override val lang = "en"
            override val baseUrl = "https://merge-refresh.invalid"
            override val supportsLatest = false

            @Volatile var hold = true

            override suspend fun getMangaUpdate(
                manga: SManga,
                chapters: List<SChapter>,
                fetchDetails: Boolean,
                fetchChapters: Boolean,
            ): SMangaUpdate {
                check(fetchChapters && manga.url == "/component")
                if (hold) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                val incoming = SChapter.create().apply {
                    url = "/fresh"
                    name = "Chapter 2"
                    chapter_number = 2f
                }
                return SMangaUpdate(manga, listOf(incoming))
            }
        }
        val merged = MergedSource()
        registry.value = registry.value + (childSource.id to childSource) + (merged.id to merged)
        val old = BackupChapter("/bookmarked", "Chapter 1", chapterNumber = 1f)
        val child = restore(BackupManga(childSource.id, "/component", "Component", chapters = listOf(old), favorite = false, initialized = true))
        val ref = BackupMergedMangaReference(true, true, 0, 0, false, "/parent", child.url, child.source)
        val owner = restore(BackupManga(merged.id, "/parent", "Parent", mergedMangaReferences = listOf(ref), initialized = true))
        val original = chapters.getChapterByMangaId(child.id).single()
        val pages = TakimiPageBookmarkStore
        pages.init(InstrumentationRegistry.getInstrumentation().targetContext)
        check(pages.addOrUpdateChecked(child.id, original.id, 1.0, original.name, 4, "partial response"))
        val updater = Injekt.get<UpdateMangaFromRemote>()
        suspend fun prepare() = updater.prepareMigrationRefresh(merged, checkNotNull(getManga.await(owner.url, owner.source))) {}
        val first = prepare()
        check(!entered.isCompleted)
        withTimeout(30_000) {
            val refresh = launch { updater.applyMigrationRefresh(first) }
            entered.await()
            refresh.cancelAndJoin()
        }
        check(chapters.getChapterByMangaId(child.id).single() == original)
        childSource.hold = false
        updater.applyMigrationRefresh(prepare())
        val saved = chapters.getChapterByMangaId(child.id)
        check(saved.single { it.url == "/fresh" }.mangaId == child.id)
        check(saved.single { it.id == original.id }.url == "/bookmarked")
        check(pages.isPageBookmarked(child.id, original.id, 4))
        check(chapters.getChapterByMangaId(owner.id).isEmpty())
        check(chapters.getMergedChapterByMangaId(owner.id).map { it.id }.toSet() == saved.map { it.id }.toSet())
        checkMigrationDownloads(childSource, checkNotNull(getManga.await(owner.url, owner.source)))
    }

    private suspend fun checkMigrationDownloads(source: HttpSource, destination: Manga) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val root = File(instrumentation.targetContext.filesDir, "migration-files")
        check(root.mkdirs())
        Injekt.get<StoragePreferences>().selectDirectory(Uri.fromFile(root).toString())
        val storage = Injekt.get<StorageManager>()
        withTimeout(15_000) {
            while (storage.getDownloadsDirectory()?.uri?.path != File(root, "downloads").path) delay(50)
        }
        val downloads = Injekt.get<DownloadManager>()
        check(downloads.awaitQueueRestoration())
        val provider = Injekt.get<DownloadProvider>()
        val row = BackupChapter("/archive", "Chapter 1", chapterNumber = 1f)
        val manga = restore(BackupManga(source.id, "/cleanup", "Migration files", chapters = listOf(row), favorite = false))
        suspend fun owner() = checkNotNull(getManga.await(manga.url, source.id))
        val folder = File(checkNotNull(provider.getMangaDir(manga.ogTitle, source).getOrThrow().uri.path))
        val previous = chapters.getChapterByMangaId(manga.id).single()
        val next = previous.copy(name = "Renamed chapter")
        fun archive(chapter: Chapter) = File(folder, provider.getChapterDirName(chapter.name, chapter.scanlator, chapter.url) + ".cbz")
        val original = archive(previous)
        val renamed = archive(next)
        ZipOutputStream(original.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("001.jpg"))
            instrumentation.context.assets.open("r7a/page.jpg").use { it.copyTo(zip) }
            zip.closeEntry()
        }
        val bytes = original.readBytes()
        suspend fun prepare() = check(downloads.prepareChapterRenames(manga, source, listOf(previous), listOf(previous to next)).isEmpty())
        prepare()
        val rollback = runCatching {
            db.await<Unit>(true) {
                chapters.update(ChapterUpdate(previous.id, name = next.name))
                throw CancellationException("Rolled back chapter rename")
            }
        }
        check(rollback.exceptionOrNull() is CancellationException)
        downloads.recoverChapterRenames(manga, source, listOf(previous))
        check(chapters.getChapterById(previous.id)?.name == previous.name)
        check(original.readBytes().contentEquals(bytes) && !renamed.exists())
        prepare()
        chapters.update(ChapterUpdate(previous.id, name = next.name))
        // KMK --> Providers can retain both size and timestamp on replacement.
        val modified = original.lastModified()
        val changed = bytes.copyOf().apply { this[size / 2] = (this[size / 2].toInt() xor 1).toByte() }
        original.writeBytes(changed)
        check(original.setLastModified(modified) && original.lastModified() == modified)
        downloads.recoverChapterRenames(manga, source, listOf(previous))
        check(original.readBytes().contentEquals(changed) && !renamed.exists())
        check(downloads.findChapterForReading(manga, next, source) == null)
        original.writeBytes(bytes)
        check(original.setLastModified(modified))
        // KMK <--
        downloads.recoverChapterRenames(manga, source, listOf(previous))
        check(!original.exists() && renamed.readBytes().contentEquals(bytes))

        val removed = owner()
        suspend fun retained() {
            check(!downloads.cleanupMigratedDownloads(removed, destination, source))
            check(renamed.readBytes().contentEquals(bytes))
        }
        val foreign = File(folder, "manual.txt").apply { writeText("external") }
        retained()
        check(foreign.readText() == "external" && foreign.delete())
        for (variant in listOf(folder.name.uppercase(), folder.name + ". ")) {
            val alias = File(folder.parentFile, variant)
            check(alias.mkdir())
            retained()
            check(alias.delete())
        }
        val update = Injekt.get<UpdateManga>()
        check(update.awaitUpdateFavorite(manga.id, true))
        retained()
        check(update.awaitUpdateFavorite(manga.id, false))
        retained()
        check(downloads.cleanupMigratedDownloads(owner(), destination, source))
        check(!folder.exists())
    }
}
// KMK <--
