package eu.kanade.tachiyomi.r7a

import android.content.ContextWrapper
import android.net.Uri
import android.os.Looper
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupMergedMangaReference
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import eu.kanade.tachiyomi.data.sync.requireChapterExports
import eu.kanade.tachiyomi.source.sourcePreferences
import exh.source.MERGED_SOURCE_ID
import exh.source.TSUMINO_OLD_ID
import exh.source.TSUMINO_SOURCE_ID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.Database
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.history.HistoryRepositoryImpl
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.data.manga.MangaRepositoryImpl
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.track.repository.TrackRepository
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
        checkChapterGuard(owner, local.id)
        execute("UPDATE chapters SET last_page_read = 12 WHERE _id = ${local.id}")
        check(chapters(owner).single().version == 10L && title(url).version == before + 1)
        row.chapters.single().version = 13
        import(row, true)
        val reset = chapters(owner).single()
        check(!reset.read && !reset.bookmark && reset.lastPageRead == 0L && reset.version == 13L && reset.dateUpload == 75L)
        check(reset.bookmarkVersion == 0L)
        val repo = Injekt.get<ChapterRepository>()
        val initial = title(url).version
        repeat(2) { repo.update(ChapterUpdate(reset.id, bookmark = true)) }
        val marked = chapters(owner).single()
        check(marked.bookmark && marked.bookmarkVersion == 1L && marked.version == 13L)
        check(title(url).version == initial + 1)
        repo.update(ChapterUpdate(reset.id, bookmark = false))
        val cleared = chapters(owner).single()
        check(!cleared.bookmark && cleared.bookmarkVersion == 2L && cleared.version == 13L)
        // An incomplete source response must not erase the removal before the next export.
        repo.applySourceRefresh(owner, listOf(cleared), listOf(cleared.id), emptyList(), emptyList())
        check(chapters(owner).single() == cleared)
        val exported = MangaBackupCreator()(listOf(owner), BackupOptions()).single().chapters.single()
        check(!exported.bookmark && exported.bookmarkVersion == 2L && exported.version == 13L)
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

    private suspend fun verifySearchReplay() {
        val legacy = BackupSavedSearch(name = "legacy", source = TSUMINO_OLD_ID)
        val exported = legacy.copy(source = TSUMINO_SOURCE_ID, filterList = "[]")
        val embedded = legacy.copy(name = "embedded", query = "other")
        val popular = BackupFeed(TSUMINO_OLD_ID)
        val feed = popular.copy(savedSearch = legacy)
        val archive = Backup(
            backupManga = listOf(BackupManga(source, "/unselected", "unselected")),
            backupSavedSearches = listOf(legacy, exported),
            backupFeeds = listOf(
                feed,
                feed.copy(savedSearch = exported),
                feed.copy(global = false),
                feed.copy(savedSearch = embedded),
                feed.copy(global = false, savedSearch = embedded),
                popular,
                popular,
            ),
        )
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        val options = RestoreOptions(false, false, false, false, false, true)
        suspend fun replay(data: Backup) = restorer.restore(data, options, notifyCompletion = false)
        val searches = "SELECT count(*) FROM saved_search WHERE source = $TSUMINO_SOURCE_ID"
        val feeds = "SELECT count(*) FROM feed_saved_search WHERE source = $TSUMINO_SOURCE_ID"
        execute(
            "CREATE TRIGGER abort_legacy_feed BEFORE INSERT ON feed_saved_search " +
                "WHEN NEW.source = $TSUMINO_SOURCE_ID AND NEW.global = 0 BEGIN SELECT RAISE(ABORT, 'feed'); END",
        )
        try {
            check(runCatching { replay(archive) }.isFailure)
            check(scalar(searches) == 0L && scalar(feeds) == 0L)
        } finally {
            execute("DROP TRIGGER abort_legacy_feed")
        }

        check(replay(archive.copy(backupFeeds = listOf(feed))) == 0)
        repeat(2) { check(replay(archive) == 0) }
        check(scalar(searches) == 2L && scalar(feeds) == 5L)
        check(scalar("$feeds AND global = 1 AND saved_search IS NULL") == 1L)
        check(scalar("$feeds AND global = 0 AND saved_search IS NOT NULL") == 2L)
        check(scalar("SELECT count(*) FROM mangas WHERE url = '/unselected'") == 0L)
    }

    private suspend fun verifySelectedSections() {
        val prefs = Injekt.get<PreferenceStore>()
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        // Each of the six independent checkboxes gets both selected and unselected neighbours.
        for (mask in 1..63) {
            val options = RestoreOptions.fromBooleanArray(BooleanArray(6) { mask and (1 shl it) != 0 })
            val key = "section_probe_$mask"
            val sourceId = source + 10_000L + mask
            val sourceKey = "source_$sourceId"
            val sourcePrefs = sourcePreferences(sourceKey)
            val search = BackupSavedSearch(key, source = sourceId)
            val row = BackupManga(sourceId, "/$key", key, categories = listOf(81L))
            val site = "https://$key.invalid"
            val entry = Backup(
                backupManga = listOf(row),
                backupCategories = listOf(BackupCategory(key, 81L, 90123L)),
                backupPreferences = listOf(BackupPreference(key, StringPreferenceValue("app"))),
                backupSourcePreferences = listOf(
                    BackupSourcePreferences(sourceKey, listOf(BackupPreference(key, StringPreferenceValue("source")))),
                ),
                backupExtensionStores = listOf(BackupExtensionStore(site, key, null, key, site, null, null, null)),
                backupSavedSearches = listOf(search),
                backupFeeds = listOf(BackupFeed(sourceId, true, search)),
            )
            check(restorer.restore(entry, options, notifyCompletion = false) == 0)
            suspend fun checkRows(query: String, selected: Boolean) {
                check(scalar("SELECT count(*) FROM $query") == if (selected) 1L else 0L) { "Section mask=$mask query=$query" }
            }
            checkRows("mangas WHERE source=$sourceId", options.libraryEntries)
            checkRows("categories WHERE name='$key' AND _id<>90123", options.categories)
            checkRows(
                "mangas_categories mc JOIN mangas m ON mc.manga_id=m._id JOIN categories c ON mc.category_id=c._id " +
                    "WHERE m.source=$sourceId AND c.name='$key'",
                options.categories && options.libraryEntries,
            )
            checkRows("extension_store WHERE index_url='$site/repo.json'", options.extensionStores)
            checkRows("saved_search WHERE source=$sourceId", options.savedSearchesFeeds)
            checkRows("feed_saved_search WHERE source=$sourceId", options.savedSearchesFeeds)
            check(prefs.getAll()[key] == if (options.appSettings) "app" else null)
            check(sourcePrefs.getString(key, null) == if (options.sourceSettings) "source" else null)
            prefs.getString(key).delete()
            sourcePrefs.edit().remove(key).apply()
            execute("DELETE FROM feed_saved_search WHERE source=$sourceId")
            execute("DELETE FROM saved_search WHERE source=$sourceId")
            execute("DELETE FROM extension_store WHERE name='$key'")
            execute("DELETE FROM mangas WHERE source=$sourceId")
            execute("DELETE FROM categories WHERE name='$key'")
        }
    }

    @Test
    fun legacyDuplicates() = runBlocking {
        verifySearchReplay()
        verifySelectedSections()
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
        checkLegacyMerge()
    }

    private suspend fun checkLegacyMerge() {
        val mergedUrl = "/legacy-merge"
        val url = "/same-path"
        val first = BackupMergedMangaReference(true, true, 0, 1, false, mergedUrl, url, TSUMINO_OLD_ID)
        val second = first.copy(isInfoManga = false, mangaSourceId = source, chapterPriority = 2, downloadChapters = true)
        val parent = BackupManga(MERGED_SOURCE_ID, mergedUrl, "old merge", mergedMangaReferences = listOf(first, second))
        val rows = listOf(parent, BackupManga(source, url, "other"), BackupManga(TSUMINO_OLD_ID, url, "old"))
        val codec = Injekt.get<kotlinx.serialization.protobuf.ProtoBuf>()
        suspend fun roundTrip(entries: List<BackupManga>) {
            val bytes = codec.encodeToByteArray(Backup.serializer(), Backup(entries))
            val archive = codec.decodeFromByteArray(Backup.serializer(), bytes)
            val restorer = BackupRestorer(context, BackupNotifier(context), false)
            check(restorer.restore(archive, RestoreOptions(true, false, false, false, false, false), notifyCompletion = false) == 0)
        }
        roundTrip(rows)
        val owner = title(mergedUrl, MERGED_SOURCE_ID)
        val left = title(url, TSUMINO_SOURCE_ID)
        val right = title(url)
        val saved = MangaBackupCreator()(listOf(owner, left, right), BackupOptions())
        val links = saved.single { it.source == MERGED_SOURCE_ID }.mergedMangaReferences
        check(links.toSet() == setOf(first.copy(mangaSourceId = TSUMINO_SOURCE_ID), second))
        roundTrip(saved.reversed())
        val query = "FROM merged WHERE merge_id = ${owner.id}"
        check(scalar("SELECT count(*) $query") == 2L)
        val items = Injekt.get<tachiyomi.domain.manga.interactor.GetMergedMangaById>().await(owner.id)
        val screenLinks = Injekt.get<tachiyomi.domain.manga.interactor.GetMergedReferencesById>().awaitStrict(owner.id)
        val downloads = Injekt.get<tachiyomi.domain.manga.interactor.GetMergedMangaForDownloading>().await(owner.id)
        check(items.map { it.id }.toSet() == setOf(left.id, right.id))
        check(screenLinks.associate { it.mangaSourceId to it.mangaId } == mapOf(left.source to left.id, right.source to right.id))
        check(downloads.single().id == right.id)
        for (item in listOf(left, right)) {
            check(scalar("SELECT manga_id $query AND manga_source = ${item.source}") == item.id)
        }
    }

    private suspend fun checkChapterGuard(owner: Manga, chapterId: Long) {
        val exported = MangaBackupCreator()(listOf(owner), BackupOptions()).single()
        val baseline = mapOf(owner.id to exported.chapters)
        val fields = listOf(
            "name = 'different'",
            "scanlator = 'different'",
            "date_upload = date_upload + 50",
            "source_order = source_order + 1",
            "memo = CAST('{}' AS BLOB)",
            "bookmark_version = bookmark_version + 1",
        )
        for (change in fields) {
            val failure = runCatching {
                db.await(true) {
                    requireChapterExports(baseline.keys, baseline)
                    driver.execute(null, "UPDATE chapters SET $change WHERE _id=$chapterId", 0).value
                    requireChapterExports(baseline.keys, baseline)
                }
            }.exceptionOrNull()
            check(failure?.message?.contains("Local chapter changed") == true)
        }
        db.await(true) { requireChapterExports(baseline.keys, baseline) }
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
        fun historyTitle(path: String) =
            BackupManga(source, path, "sessions", chapters = listOf(BackupChapter("/a", "A"), BackupChapter("/b", "B")))
        import(historyTitle(url))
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
        check(repo.resetHistory(emptyList()) && repo.resetHistoryByMangaIds(emptyList()))
        val idA = scalar("SELECT _id FROM history WHERE chapter_id = ${a.id}")
        val idB = scalar("SELECT _id FROM history WHERE chapter_id = ${b.id}")
        check(repo.resetHistory(listOf(idB), userInitiated = false))
        check(db.await { historyQueries.getChapterHistoryResetAt(listOf(owner.id)).executeAsList() }.isEmpty())
        // An error after writing the cutoff must abort both tables.
        execute(
            "CREATE TRIGGER reject_test_reset BEFORE UPDATE OF last_read ON history " +
                "WHEN NEW.chapter_id = ${a.id} AND NEW.last_read = 0 BEGIN SELECT RAISE(ABORT, 'reset test'); END",
        )
        try {
            check(!repo.resetHistory(listOf(idA)))
        } finally {
            execute("DROP TRIGGER reject_test_reset")
        }
        check(repo.getReadingSessions(setOf(owner.id)).single() == session)
        check(db.await { historyQueries.getChapterHistoryResetAt(listOf(owner.id)).executeAsList() }.isEmpty())
        check(repo.resetHistory(listOf(idA, idA)))
        val chapterReset = db.await { historyQueries.getChapterHistoryResetAt(listOf(owner.id)).executeAsOne() }
        check(chapterReset.chapter_id == a.id && chapterReset.reset_at_millis > 0)
        check(repo.resetHistoryByMangaIds(listOf(owner.id)))
        val titleReset = db.await { historyQueries.getMangaHistoryResetAt(listOf(owner.id)).executeAsOne() }
        check(titleReset.manga_id == owner.id && titleReset.reset_at_millis > 0)
        val cutoffs = db.await {
            historyQueries.getHistoryResetAtByChapterIds(listOf(a.id, b.id)).executeAsList()
                .associate { it.chapter_id to requireNotNull(it.reset_at_millis) }
        }
        check(cutoffs.getValue(a.id) >= chapterReset.reset_at_millis)
        check(cutoffs.getValue(b.id) >= titleReset.reset_at_millis)
        check(repo.getReadingSessions(setOf(owner.id)).isEmpty())
        check(scalar("SELECT count(*) FROM history WHERE chapter_id IN (${a.id},${b.id}) AND last_read > 0") == 0L)
        check(scalar("SELECT time_read FROM history WHERE chapter_id = ${a.id}") == 123L)
        // KMK --> Delayed chapter transfers and reader callbacks cannot resurrect a cleared title.
        val stale = session.copy(chapterId = b.id, readAt = Date(cutoffs.getValue(b.id)))
        val beforeClear = session.copy(sessionId = "late")
        List(4) {
            async(Dispatchers.IO) {
                repo.recordReadingSession(beforeClear)
                check(repo.copyReadTimestamps(listOf(stale, session)).isEmpty())
            }
        }.awaitAll()
        check(repo.getReadingSessions(setOf(owner.id)).isEmpty())
        check(scalar("SELECT count(*) FROM history WHERE chapter_id IN (${a.id},${b.id}) AND last_read > 0") == 0L)
        check(scalar("SELECT time_read FROM history WHERE chapter_id = ${a.id}") == 123L)
        // KMK <--
        // Race a real destination clear with repeated transfers and delayed session saves.
        // Both orders must converge. The pending transfer carries a genuinely newer timestamp.
        val concurrent = session.copy(chapterId = b.id, readAt = Date(cutoffs.getValue(b.id) + 1), sessionId = "raced")
        kotlinx.coroutines.delay(5)
        val startRace = kotlinx.coroutines.CompletableDeferred<Unit>()
        val contenders = listOf(
            async(Dispatchers.IO) {
                startRace.await()
                check(repo.resetHistoryByMangaIds(listOf(owner.id)))
            },
            async(Dispatchers.IO) {
                startRace.await()
                repeat(3) { repo.copyReadTimestamps(listOf(concurrent)) }
            },
            async(Dispatchers.IO) {
                startRace.await()
                repeat(3) { repo.recordReadingSession(concurrent) }
            },
        )
        startRace.complete(Unit)
        contenders.awaitAll()
        check(repo.getReadingSessions(setOf(owner.id)).isEmpty())
        check(scalar("SELECT last_read FROM history WHERE chapter_id = ${b.id}") == 0L)
        val afterRace = db.await { historyQueries.getMangaHistoryResetAt(listOf(owner.id)).executeAsOne().reset_at_millis }
        check(afterRace >= concurrent.readAt.time)
        // Cancel while producing the second migration row. The batch must roll back.
        val cancelled = launch(Dispatchers.IO) {
            val job = coroutineContext.job
            repo.copyReadTimestamps(object : AbstractList<HistoryUpdate>() {
                override val size = 2

                override fun get(index: Int): HistoryUpdate {
                    if (index == 1) job.cancel()
                    return session.copy(chapterId = b.id, readAt = Date(afterRace + 6000L + index))
                }
            })
        }
        cancelled.join()
        check(cancelled.isCancelled)
        check(scalar("SELECT last_read FROM history WHERE chapter_id = ${b.id}") == 0L)
        val fresh = session.copy(sessionId = "new", readAt = Date(afterRace + 1))
        repo.recordReadingSession(fresh)
        check(repo.getReadingSessions(setOf(owner.id)).single() == fresh)
        val initialGlobal = db.await { historyQueries.getGlobalHistoryResetAt().executeAsOne() }
        // Roll back the whole scenario so other instrumentation methods keep their history.
        val aborted = runCatching {
            db.await(true) {
                check(repo.deleteAllHistory())
                check(repo.getAllReadingSessions().isEmpty())
                val global = requireNotNull(historyQueries.getGlobalHistoryResetAt().executeAsOne())
                check(global > 0)
                // KMK --> Even after physical deletion, a late transfer must respect the local clear.
                repo.recordReadingSession(session)
                check(repo.copyReadTimestamps(listOf(session, stale)).isEmpty())
                check(repo.getReadingSessions(setOf(owner.id)).isEmpty())
                check(repo.getHistoryByMangaId(owner.id).isEmpty())
                // Delete and re-add a different synthetic title with new local IDs, after a global clear.
                val lost = historyTitle("/readded")
                import(lost)
                val deleted = title(lost.url)
                execute("DELETE FROM mangas WHERE _id = ${deleted.id}")
                import(historyTitle("/reserve-id"))
                import(lost)
                val restored = title(lost.url)
                check(restored.id != deleted.id)
                val incoming = BackupManga(source, lost.url, lost.title, history = listOf(BackupHistory("/a", 5000, 123)))
                import(incoming, sync = true)
                check(repo.getHistoryByMangaId(restored.id).isEmpty())
                import(incoming)
                check(repo.getHistoryByMangaId(restored.id).single().readAt?.time == 5000L)
                // KMK <--
                check(
                    historyQueries.getHistoryResetAtByChapterIds(listOf(a.id, b.id)).executeAsList().all {
                        requireNotNull(it.reset_at_millis) >= global
                    },
                )
                import(exported)
                check(repo.getReadingSessions(setOf(owner.id)).single() == session)
                check(repo.resetHistoryByMangaIds(listOf(owner.id)))
                check(historyQueries.getGlobalHistoryResetAt().executeAsOne() == global)
                error("roll back local cutoffs")
            }
        }.exceptionOrNull()
        check(aborted?.message == "roll back local cutoffs")
        check(repo.getReadingSessions(setOf(owner.id)).single() == fresh)
        check(db.await { historyQueries.getGlobalHistoryResetAt().executeAsOne() } == initialGlobal)
    }

    private val editsRoot get() = File(context.cacheDir, "atomic-edit")
    private fun edits(root: File = editsRoot) = CustomMangaRepositoryImpl(
        object : ContextWrapper(context) {
            override fun getExternalFilesDir(type: String?): File = root
        },
    )

    // The exact decoder and row selection used by the build 202 repository.
    private fun legacyEdits(root: File = editsRoot): Map<Long, CustomMangaInfo> {
        val rows = kotlinx.serialization.json.Json.decodeFromString(
            CustomMangaRepositoryImpl.MangaList.serializer(),
            File(root, "edits.json").readText(),
        )
        return rows.mangas.orEmpty().mapNotNull { row ->
            val owner = row.id ?: return@mapNotNull null
            owner to row.toManga()
        }.toMap()
    }

    @Test
    fun seedDurableEdits() = runBlocking {
        check(editsRoot.mkdirs())
        seedBeforeCommit(existing = true)
        seedBeforeCommit(existing = false)
        EditOwnershipChecks(context, editsRoot).seed()
        val repo = edits()
        repo.set(CustomMangaInfo(1, "first"))
        val edit = checkNotNull(repo.getRevisionStrict(1))
        check(edit.modifiedAtMillis > 0L)
        val outcomes = List(12) { index ->
            async(Dispatchers.IO) { repo.compareAndSet(edit, edit.copy(title = "edit-$index")) }
        }.awaitAll()
        check(outcomes.count { it } == 1)
        val winner = repo.getStrict(1)
        check(winner != null && winner == edits().getStrict(1))
        check(winner.modifiedAtMillis > edit.modifiedAtMillis)
        check(legacyEdits() == mapOf(1L to winner.copy(modifiedAtMillis = 0)))
        check(!repo.restoreRevision(edit, edit.copy(title = "stale")))
        File(editsRoot, "edits.json").copyTo(File(editsRoot, "edits.json.bak"))
        File(editsRoot, "edits.json").writeText("incomplete")
        File(editsRoot, "edits.json.new").writeText("interrupted")
    }

    @Test
    fun recoverDurableEdits() = runBlocking {
        val checks = EditOwnershipChecks(context, editsRoot)
        checks.recover()
        verifyJournalRecovery()
        replayBeforeCommit(existing = false)
        replayBeforeCommit(existing = true)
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
        val removed = checkNotNull(edits().getRevisionStrict(1))
        check(!removed.hasEdits && removed.modifiedAtMillis > winner.modifiedAtMillis)
        check(legacyEdits().isEmpty())
        check(edits().highestReservedId() == 1L)
        repo.set(CustomMangaInfo(1, null))
        check(edits().getRevisionStrict(1) == removed)
        repo.set(CustomMangaInfo(1, "recreated"))
        check(checkNotNull(edits().getStrict(1)).modifiedAtMillis > removed.modifiedAtMillis)

        val file = File(editsRoot, "edits.json")
        file.writeText("""{"mangas":[{"id":1,"title":"old"}]}""")
        check(edits().getRevisionStrict(1) == CustomMangaInfo(1, "old"))
        check(edits().highestReservedId() == 1L)
        file.writeText("""{"mangas":[{"id":1,"title":"a"},{"id":1,"title":"b"}]}""")
        check(runCatching { edits().getStrict(1) }.isFailure)
        val unknown = """{"mangas":[{"title":"takimisu.custom-revisions.v2","description":"[]"}]}"""
        file.writeText(unknown)
        check(runCatching { edits().set(winner) }.isFailure && file.readText() == unknown)
        checkMetadataRollback()
        checkOwnerReservation()
        file.writeText("broken")
        val corrupt = edits()
        check(runCatching { corrupt.set(winner) }.isFailure && file.readText() == "broken")
        checkUnreadableOwners(corrupt)
        checkRecoveryCandidates()
        checkFailedFileRestore()
        import(BackupManga(source, "/edit-observer", "original"))
        checks.openScreens(title("/edit-observer"))
    }

    private fun interruptedTitle(existing: Boolean) = BackupManga(
        source,
        "/precommit-$existing",
        "restored",
        chapters = listOf(BackupChapter("/precommit-chapter-$existing", "chapter", bookmark = true)),
        customTitle = "incoming-$existing",
        customModifiedAt = 200,
        version = 10,
    )

    // Snapshot the actual published bytes before the outer SQL transaction commits.
    // Let normal rollback run on the live file. The copy models a lost rollback callback.
    private suspend fun seedBeforeCommit(existing: Boolean) {
        val live = File(editsRoot, "live-$existing").apply { check(mkdirs()) }
        val snapshot = File(editsRoot, "precommit-$existing").apply { check(mkdirs()) }
        val row = interruptedTitle(existing)
        val restorer = MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(edits(live)))
        if (existing) {
            val original = BackupManga(source, row.url, "original", customTitle = "local", customModifiedAt = 100)
            db.await(true) {
                val beforeReceipt = editReceiptQueries.readReceipt().executeAsOne()
                restorer.restore(original, emptyList())
                seedPendingEdits(beforeReceipt, editReceiptQueries.readReceipt().executeAsOne(), committed = true)
                snapshotJournal(live, "committed")
            }
        }
        val failure = runCatching {
            db.await(true) {
                val beforeReceipt = editReceiptQueries.readReceipt().executeAsOne()
                restorer.restore(row, emptyList())
                if (existing) seedPendingEdits(beforeReceipt, editReceiptQueries.readReceipt().executeAsOne(), committed = false)
                snapshotJournal(live, "rolled-back-$existing")
                val owner = title(row.url)
                check(owner.ogTitle == row.title && chapters(owner).single().bookmark)
                File(live, "edits.json").copyTo(File(snapshot, "edits.json"))
                check(edits(snapshot).getRevisionStrict(owner.id) == CustomMangaInfo(owner.id, row.customTitle, modifiedAtMillis = 200))
                error("interrupt before commit")
            }
        }.exceptionOrNull()
        check(failure?.message == "interrupt before commit")
        val id = checkNotNull(edits(snapshot).highestReservedId())
        val before = if (existing) CustomMangaInfo(id, "local", modifiedAtMillis = 100) else null
        check(edits(live).getRevisionStrict(id) == before)
        check(scalar("SELECT count(*) FROM chapters WHERE url='${row.chapters.single().url}'") == 0L)
    }

    // Leave real journal files pending across the workflow's process stop. These isolated repositories
    // share the live transaction's receipt and intentionally never receive a completion callback.
    private fun seedPendingEdits(before: String, after: String, committed: Boolean) {
        check(before != after)
        for (superseded in listOf(false, true)) {
            val root = File(editsRoot, "pending-$committed-$superseded").apply { check(mkdirs()) }
            val repo = edits(root)
            val local = CustomMangaInfo(11, "before", modifiedAtMillis = 100)
            val selected = local.copy(title = "imported", modifiedAtMillis = 200)
            check(repo.restoreRevision(null, local))
            check(repo.beginRestore(local, selected, before, after))
            check(repo.get(11) == local && runCatching { repo.getRevisionStrict(11) }.isFailure)

            // Editing a different title must not publish the speculative title to open screens.
            repo.set(CustomMangaInfo(12, "independent"))
            check(repo.get(11) == local && repo.getStrict(12)?.title == "independent")
            if (superseded) {
                repo.set(CustomMangaInfo(11, null))
                check(repo.get(11) == null)
            }
            check(File(root, "edits.json.restore").isFile)
        }
    }

    private suspend fun verifyPendingEdits(database: Database) {
        for (committed in listOf(false, true)) {
            for (superseded in listOf(false, true)) {
                val root = File(editsRoot, "pending-$committed-$superseded")
                val journal = File(root, "edits.json.restore")
                check(journal.isFile)
                val isolated = object : ContextWrapper(context) {
                    override fun getExternalFilesDir(type: String?): File = root
                }
                val repo = CustomMangaRepositoryImpl(isolated) { database.editReceiptQueries.readReceipt().executeAsOne() }
                repo.awaitReady()
                val recovered = checkNotNull(repo.getRevisionStrict(11))
                when {
                    superseded -> check(!recovered.hasEdits && recovered.modifiedAtMillis > 200)
                    committed -> check(recovered == CustomMangaInfo(11, "imported", modifiedAtMillis = 200))
                    else -> check(recovered == CustomMangaInfo(11, "before", modifiedAtMillis = 100))
                }
                check(!journal.exists() && repo.getStrict(12)?.title == "independent")
                val reopened = edits(root)
                check(reopened.getRevisionStrict(11) == recovered && reopened.getStrict(12) == repo.getStrict(12))
            }
        }
    }

    private fun snapshotJournal(live: File, name: String) {
        val snapshot = File(editsRoot, name).apply { check(mkdirs()) }
        for (part in listOf("edits.json", "edits.json.restore")) {
            File(live, part).copyTo(File(snapshot, part))
        }
    }

    // These snapshots all refer to the same final SQL receipt. Recover before the next import.
    private suspend fun verifyJournalRecovery() {
        val database = Injekt.get<Database>()
        verifyPendingEdits(database)
        for (name in listOf("committed", "rolled-back-true", "rolled-back-false")) {
            val root = File(editsRoot, name)
            val journal = File(root, "edits.json.restore")
            val base = File(root, "edits.json")
            val original = base.readBytes()
            val evidence = journal.readBytes()
            val owner = legacyEdits(root).keys.single()
            val isolated = object : ContextWrapper(context) {
                override fun getExternalFilesDir(type: String?): File = root
            }
            val foreign = CustomMangaRepositoryImpl(isolated) { "unrelated database" }
            foreign.awaitReady()
            check(foreign.highestReservedId() == null)
            check(base.readBytes().contentEquals(original) && journal.readBytes().contentEquals(evidence))
            val recovered = CustomMangaRepositoryImpl(isolated) {
                check(Looper.myLooper() != Looper.getMainLooper())
                database.editReceiptQueries.readReceipt().executeAsOne()
            }
            recovered.awaitReady()
            val expected = if (name == "rolled-back-false") null else CustomMangaInfo(owner, "local", modifiedAtMillis = 100)
            check(recovered.getRevisionStrict(owner) == expected && !journal.exists())
            check(edits(root).getRevisionStrict(owner) == expected)
            check(legacyEdits(root)[owner] == expected?.copy(modifiedAtMillis = 0))
            if (name == "committed") check(base.readBytes().contentEquals(original))
        }
    }

    // Runs in the next instrumentation process. A replay is explicit, not automatic recovery.
    private suspend fun replayBeforeCommit(existing: Boolean) {
        val snapshot = File(editsRoot, "precommit-$existing")
        val repo = edits(snapshot)
        val row = interruptedTitle(existing)
        val id = checkNotNull(repo.highestReservedId())
        val incoming = CustomMangaInfo(id, row.customTitle, modifiedAtMillis = 200)
        check(repo.getRevisionStrict(id) == incoming)
        if (existing) {
            val owner = title(row.url)
            check(owner.id == id && owner.ogTitle == "original" && chapters(owner).isEmpty())
            repo.set(CustomMangaInfo(id, "edited after restart"))
        } else {
            // Both allocators must skip the orphan, even when SQLite would reuse its ID.
            val owners = MangaRepositoryImpl(db, repo)
            check(scalar("SELECT MAX(_id) FROM mangas") == id - 1)
            val other = Manga.create().copy(source = source, url = "/precommit-network", ogTitle = "network")
            val network = owners.insertNetworkManga(listOf(other)).single()
            check(network.id > id && repo.getRevisionStrict(network.id) == null)
            val exporter = MangaBackupCreator(getCustomMangaInfo = GetCustomMangaInfo(repo))
            val exported = exporter(listOf(network), BackupOptions()).single()
            check(exported.customTitle == null && !exported.customCleared && exported.customModifiedAt == 0L)
            owners.deleteManga(network.id)
            check(scalar("SELECT MAX(_id) FROM mangas") == id - 1)
        }
        val expected = checkNotNull(repo.getRevisionStrict(id))
        val restorer = MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(repo))
        repeat(2) { restorer.restore(row, emptyList()) }
        val restored = title(row.url)
        check(restored.ogTitle == row.title && chapters(restored).single().bookmark)
        val reopened = edits(snapshot)
        check(reopened.getRevisionStrict(id) == expected)
        if (existing) {
            check(restored.id == id && expected.title == "edited after restart" && expected.modifiedAtMillis > 200)
        } else {
            check(restored.id > id && expected == incoming)
            check(reopened.getRevisionStrict(restored.id) == incoming.copy(id = restored.id))
            check(scalar("SELECT count(*) FROM mangas WHERE _id=$id") == 0L)
        }
    }

    private suspend fun checkUnreadableOwners(corrupt: CustomMangaRepositoryImpl) {
        check(corrupt.highestReservedId() == null)
        val disconnected = CustomMangaRepositoryImpl(object : ContextWrapper(context) {
            override fun getExternalFilesDir(type: String?): File? = null
        })
        check(disconnected.highestReservedId() == null)
        val existing = title("/new-owner")
        val next = existing.copy(url = "/unreadable-next")
        val owners = MangaRepositoryImpl(db, corrupt)
        check(owners.insertNetworkManga(listOf(existing)).single().id == existing.id)
        check(runCatching { owners.insertNetworkManga(listOf(existing, next)) }.isFailure)
        val restorer = MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(corrupt))
        check(runCatching { restorer.restore(BackupManga(source, next.url, "new"), emptyList()) }.isFailure)
        check(scalar("SELECT count(*) FROM mangas WHERE url='/unreadable-next'") == 0L)
        check(File(editsRoot, "edits.json").readText() == "broken")
    }

    private fun checkRecoveryCandidates() {
        val root = File(editsRoot, "recovery").apply { check(mkdirs()) }
        val only = File(root, "edits.json.new")
        val valid = """{"mangas":[{"id":777,"title":"keep"}]}"""
        only.writeText(valid)
        check(edits(root).highestReservedId() == null && only.readText() == valid)
        val base = File(root, "edits.json")
        check(only.renameTo(base))
        val legacy = File(root, "edits.json.bak")
        for (candidate in listOf("broken", valid.replace("keep", "other"))) {
            legacy.writeText(candidate)
            val blocked = edits(root)
            check(blocked.highestReservedId() == null)
            check(runCatching { blocked.set(CustomMangaInfo(1, "write")) }.isFailure)
            check(base.readText() == valid && legacy.readText() == candidate)
        }
        check(legacy.delete())
        check(edits(root).highestReservedId() == 777L)
    }

    private suspend fun checkFailedFileRestore() {
        val root = File(editsRoot, "rollback").apply { check(mkdirs()) }
        val file = File(root, "edits.json")
        edits(root).set(CustomMangaInfo(1, "first"))
        val results = coroutineScope {
            listOf(edits(root), edits(root)).mapIndexed { index, writer ->
                async(Dispatchers.IO) { runCatching { writer.set(CustomMangaInfo(1, "writer-$index")) }.isSuccess }
            }.awaitAll()
        }
        check(results.count { it } == 1)
        check(edits(root).getStrict(1)?.title == "writer-${results.indexOf(true)}")
        val stale = edits(root)
        edits(root).set(CustomMangaInfo(1, "newer"))
        val before = file.readBytes()
        val row = BackupManga(
            source,
            "/failed-edit-restore",
            "new",
            customTitle = "remote",
            customModifiedAt = 100,
            chapters = listOf(BackupChapter("/edit-chapter", "first")),
        )
        val restorer = MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(stale))
        check(runCatching { restorer.restore(row, emptyList()) }.isFailure)
        check(restorer.restoreStage == "custom_metadata")
        check(stale.highestReservedId() == null)
        check(before.contentEquals(file.readBytes()) && !File(root, "edits.json.new").exists())
        check(scalar("SELECT count(*) FROM mangas WHERE url='/failed-edit-restore'") == 0L)
        check(scalar("SELECT count(*) FROM chapters WHERE url='/edit-chapter'") == 0L)
        MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(edits(root))).restore(row, emptyList())
        val owner = title(row.url)
        val reopened = edits(root)
        check(reopened.getStrict(1)?.title == "newer" && reopened.getStrict(owner.id)?.title == "remote")
        check(chapters(owner).single().url == "/edit-chapter")
    }

    private suspend fun checkOwnerReservation() {
        val owners = Injekt.get<MangaRepository>()
        val edits = Injekt.get<tachiyomi.domain.manga.interactor.SetCustomMangaInfo>()
        val oldUrl = "/deleted-edit"
        import(BackupManga(source, oldUrl, "base", customTitle = "private", customModifiedAt = 50L))
        val old = title(oldUrl)
        check(old.title == "private" && scalar("SELECT MAX(_id) FROM mangas") == old.id)
        owners.deleteManga(old.id)
        val row = Manga.create().copy(source = source, url = "/network-owner", ogTitle = "network")
        val batch = owners.insertNetworkManga(listOf(row, row, row.copy(url = "/second-owner")))
        val first = batch.first()
        check(first.id > old.id && batch[1].id == first.id && batch[2].id > first.id)
        check(edits.getRevisionStrict(first.id) == null)
        val removed = batch[2]
        edits.set(CustomMangaInfo(removed.id, "private"))
        edits.set(CustomMangaInfo(removed.id, null))
        owners.deleteManga(removed.id)
        import(BackupManga(source, "/new-owner", "new"))
        val fresh = title("/new-owner")
        check(fresh.id > removed.id && fresh.title == "new")
        val saved = MangaBackupCreator()(listOf(fresh), BackupOptions()).single()
        check(saved.customTitle == null && !saved.customCleared && saved.customModifiedAt == 0L)
        checkExtremeLegacyReservations()
    }

    private suspend fun checkExtremeLegacyReservations() {
        val directory = File(editsRoot, "extreme-edits").apply { check(mkdir()) }
        val deleted = scalar("SELECT max(_id) FROM mangas") + 500L
        File(directory, "edits.json").writeText(
            """{"mangas":[{"id":$deleted,"title":"old"},{"id":9223372036854775807,"title":"extreme"}]}""",
        )
        val repo = edits(directory)
        check(repo.highestReservedId() == Long.MAX_VALUE)
        check(repo.nextMangaId(100L) { deleted + 10L } == deleted + 11L)
        check(repo.nextMangaId(Long.MAX_VALUE) { 0L } == null)
        val owners = MangaRepositoryImpl(db, repo)
        val network = Manga.create().copy(source = source, url = "/extreme-network", ogTitle = "network")
        val rows = owners.insertNetworkManga(listOf(network, network, network.copy(url = "/extreme-second")))
        val first = rows.first().id
        check(first > deleted && rows[1].id == first && rows[2].id == first + 1L)
        repo.set(CustomMangaInfo(rows[2].id, "private"))
        repo.set(CustomMangaInfo(rows[2].id, null))
        owners.deleteManga(rows[2].id)
        val reopened = edits(directory)
        val restorer = MangaRestorer(setCustomMangaInfo = SetCustomMangaInfo(reopened))
        val backup = BackupManga(source, "/extreme-import", "restored")
        repeat(2) { restorer.restore(backup, emptyList()) }
        val restored = title("/extreme-import")
        check(restored.id == first + 2L && reopened.getRevisionStrict(restored.id) == null)
        check(reopened.getStrict(deleted)?.title == "old")
        check(reopened.getStrict(Long.MAX_VALUE)?.title == "extreme")
        check(reopened.getRevisionStrict(first + 1L)?.hasEdits == false)
    }

    private suspend fun checkMetadataRollback() {
        val url = "/durable-edits"
        val row = BackupManga(source, url, "base", customTitle = "local", customModifiedAt = 100)
        import(row)
        val owner = title(url)
        val read = Injekt.get<tachiyomi.domain.manga.interactor.GetCustomMangaInfo>()
        val write = Injekt.get<tachiyomi.domain.manga.interactor.SetCustomMangaInfo>()
        val local = checkNotNull(read.getRevisionStrict(owner.id))
        check(local.title == "local" && local.modifiedAtMillis == 100L)
        val next = BackupManga(source, url, "next", customTitle = "imported", customModifiedAt = 200)
        for (intervening in listOf(false, true)) {
            val failure = runCatching {
                db.await(true) {
                    import(next)
                    check(read.get(owner.id)?.title == "local")
                    check(runCatching { read.getRevisionStrict(owner.id) }.isFailure)
                    if (intervening) write.set(CustomMangaInfo(owner.id, "newer user edit"))
                    error("rollback fixture")
                }
            }.exceptionOrNull()
            check(failure?.message == "rollback fixture")
            val after = checkNotNull(read.getRevisionStrict(owner.id))
            if (intervening) {
                check(after.title == "newer user edit" && after.modifiedAtMillis > 200L)
            } else {
                check(after == local)
            }
        }
        val current = checkNotNull(read.getRevisionStrict(owner.id))
        val deleted = BackupManga(source, url, "base", customCleared = true, customModifiedAt = current.modifiedAtMillis + 1)
        MangaRestorer(true, expectedCustomInfo = { current }).restore(deleted, emptyList())
        check(read.getStrict(owner.id) == null)
        val backup = MangaBackupCreator()(listOf(owner), BackupOptions()).single()
        check(backup.customCleared && backup.customModifiedAt == deleted.customModifiedAt)
        val omitted = MangaBackupCreator()(listOf(owner), BackupOptions(customInfo = false)).single()
        check(!omitted.customCleared && omitted.customModifiedAt == 0L)
        import(next)
        check(read.getStrict(owner.id) == null)
    }

    private val oldArchive get() = File(context.filesDir, "legacy-sections.tachibk")
    private val previousId get() = File(context.filesDir, "legacy-owner")

    private suspend fun runLegacyWorker(expected: WorkInfo.State) {
        val manager = WorkManager.getInstance(context)
        val name = "BackupRestore"
        val before = manager.getWorkInfosForUniqueWork(name).await().map { it.id }.toSet()
        check(BackupRestoreJob.start(context, Uri.fromFile(oldArchive), RestoreOptions()))
        withTimeout(30_000) {
            var result = manager.getWorkInfosForUniqueWork(name).await().single { it.id !in before }
            while (!result.state.isFinished) {
                delay(100)
                result = checkNotNull(manager.getWorkInfoById(result.id).await())
            }
            check(result.state == expected)
        }
    }

    private suspend fun failAfterLibraryCommit() {
        val parser = Injekt.get<ProtoBuf>()
        val sourceId = source + 92L
        val search = BackupSavedSearch("old-section", source = sourceId)
        val metadata = Backup(
            emptyList(),
            backupCategories = listOf(BackupCategory("old-section", 9)),
            backupSavedSearches = listOf(search),
            backupFeeds = listOf(BackupFeed(sourceId, true, search)),
            backupPreferences = listOf(BackupPreference("legacy_section_commit", StringPreferenceValue("ok"))),
        )
        val row = BackupManga(
            sourceId,
            "/old-section",
            "legacy",
            categories = listOf(9L),
            chapters = listOf(BackupChapter("/old-chapter", "one", bookmark = true)),
            history = listOf(BackupHistory("/old-chapter", 90000, 321)),
        )
        // Old metadata-first protobuf with an unknown, retired source tag. Force the feeds
        // transaction to abort after the library was committed and before app preferences.
        oldArchive.writeBytes(
            parser.encodeToByteArray(Backup.serializer(), metadata) +
                byteArrayOf(-94, 6, 2, 8, 1) +
                parser.encodeToByteArray(Backup.serializer(), Backup(listOf(row))),
        )
        execute(
            "CREATE TRIGGER abort_old_feed BEFORE INSERT ON feed_saved_search " +
                "WHEN NEW.source = $sourceId BEGIN SELECT RAISE(ABORT, 'feed'); END",
        )
        try {
            runLegacyWorker(WorkInfo.State.FAILED)
        } finally {
            execute("DROP TRIGGER abort_old_feed")
        }
        check(scalar("SELECT count(*) FROM saved_search WHERE source=$sourceId") == 0L)
        check("legacy_section_commit" !in Injekt.get<PreferenceStore>().getAll())
        previousId.writeText(title("/old-section", sourceId).id.toString())
    }

    private suspend fun replayAfterRestart() {
        val sourceId = source + 92L
        val id = previousId.readText().toLong()
        check(title("/old-section", sourceId).id == id)
        val chapter = chapters(title("/old-section", sourceId)).single()
        check(chapter.bookmark)
        repeat(2) {
            runLegacyWorker(WorkInfo.State.SUCCEEDED)
            check(title("/old-section", sourceId).id == id)
            check(chapters(title("/old-section", sourceId)).single().id == chapter.id)
            check(scalar("SELECT time_read FROM history WHERE chapter_id=" + chapter.id) == 321L)
            check(scalar("SELECT count(*) FROM mangas_categories WHERE manga_id=$id") == 1L)
            check(scalar("SELECT count(*) FROM categories WHERE name='old-section'") == 1L)
            check(scalar("SELECT count(*) FROM saved_search WHERE source=$sourceId") == 1L)
            check(scalar("SELECT count(*) FROM feed_saved_search WHERE source=$sourceId") == 1L)
            check(Injekt.get<PreferenceStore>().getString("legacy_section_commit").get() == "ok")
        }
    }

    // The later removal of media 42 must not affect the current binding to 41 on the same service.
    private val archiveTracks = listOf(BackupTrackLink(99998, 41, 3, false), BackupTrackLink(99998, 42, 4, true))

    private fun archiveShelves() = listOf(
        BackupCategory("Kept shelf", 81, syncKey = "c".repeat(32), revision = 5),
        BackupCategory("Dropped shelf", 82, syncKey = "d".repeat(32), revision = 6),
    )

    private fun checkArchiveShelves(categories: List<BackupCategory>) {
        for (expected in archiveShelves()) {
            val saved = categories.single { it.syncKey == expected.syncKey }
            check(saved.name == expected.name && saved.revision == expected.revision)
        }
    }

    private fun checkArchiveLinks(row: BackupManga, kept: Long, dropped: Long) {
        check(row.categories == listOf(kept))
        check(row.categoryLinks.sortedBy { it.removed } == listOf(BackupCategoryLink(kept, 3, false), BackupCategoryLink(dropped, 4, true)))
        check(row.tracking.single().mediaId == 41L)
        check(row.trackLinks.sortedBy { it.mediaId } == archiveTracks)
    }

    @Test
    fun seedNativeRotation() = runBlocking {
        val url = "/archive"
        val shelves = archiveShelves()
        CategoriesRestorer()(shelves)
        val row = BackupManga(
            source,
            url,
            "rotation",
            chapters = listOf(BackupChapter("/c", "first", bookmark = true)),
            history = listOf(BackupHistory("/c", 50000, 200)),
            categories = listOf(81),
            categoryLinks = listOf(BackupCategoryLink(81, 3, false), BackupCategoryLink(82, 4, true)),
            tracking = listOf(BackupTracking(99998, 3, mediaId = 41, title = "Current")),
            trackLinks = archiveTracks,
        )
        MangaRestorer(false).restore(row, shelves)
        val owner = title(url)
        val kept = Injekt.get<GetCategories>().await(owner.id).single()
        Injekt.get<LibraryPreferences>().defaultCategory().set(kept.id.toInt())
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
            check(saved.categories.isNotEmpty() == options.categories && saved.categoryLinks.isNotEmpty() == options.categories)
            check(saved.tracking.isNotEmpty() == options.tracking && saved.trackLinks.isNotEmpty() == options.tracking)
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
        failAfterLibraryCommit()
    }

    @Test
    fun verifyNativeRotation() = runBlocking {
        replayAfterRestart()
        val dir = File(context.filesDir, "rotation")
        val decoder = BackupDecoder(context)
        val previous = File(dir, "manual.tachibk")
        val old = previous.readBytes()
        val creator = BackupCreator(context, true)
        // KMK --> Files copied by another writer may carry an unavailable or future timestamp.
        val untouched = listOf(0L, System.currentTimeMillis() + 86_400_000L).mapIndexed { i, time ->
            previous.copyTo(File(dir, "${context.packageName}_2020-04-0${i + 1}_00-00.tachibk")).also {
                check(it.setLastModified(time))
            }
        }
        val paths = List(6) { creator.backup(Uri.fromFile(dir), BackupOptions()) }
        untouched.forEach {
            check(it.readBytes().contentEquals(old))
            check(it.delete())
        }
        // KMK <--
        check(paths.distinct().size == paths.size)
        check(previous.readBytes().contentEquals(old))
        val copies = dir.listFiles().orEmpty().filter { it != previous && runCatching { decoder.decode(Uri.fromFile(it)) }.isSuccess }
        check(copies.size == 4)
        check(copies.none { it.name.contains("2020-05") })
        val saved = decoder.decode(Uri.parse(paths.last()))
        val restored = saved.backupManga.single { it.url == "/archive" }
        check(restored.history.single().readDuration == 200L && restored.chapters.single().bookmark)
        val manual = decoder.decode(Uri.fromFile(previous))
        for (archive in listOf(manual, saved)) {
            checkArchiveShelves(archive.backupCategories)
            check(archive.categoryRemovals.isEmpty())
            val orders = archive.backupCategories.associate { it.name to it.order }
            checkArchiveLinks(archive.backupManga.single { it.url == "/archive" }, orders.getValue("Kept shelf"), orders.getValue("Dropped shelf"))
        }
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        suspend fun exported() = MangaBackupCreator()(listOf(title("/archive")), BackupOptions()).single()
        execute("DELETE FROM mangas WHERE _id = ${title("/archive").id}")
        // Simulate a destination with unrelated local IDs and no previous deletion for these keys.
        val keys = archiveShelves().map { it.syncKey }.toSet()
        val names = archiveShelves().map { it.name }.toSet()
        val oldIds = manual.backupCategories.filter { it.syncKey in keys }.map { it.id }
        val defaultCategory = Injekt.get<LibraryPreferences>().defaultCategory()
        defaultCategory.delete()
        execute("DELETE FROM category_identity WHERE category_id IN (${oldIds.joinToString()})")
        execute("DELETE FROM categories WHERE _id IN (${oldIds.joinToString()})")
        check(restorer.restore(manual, RestoreOptions(categories = false), notifyCompletion = false) == 0)
        val exportShelves = CategoriesBackupCreator()
        check(defaultCategory.get() == -1)
        check(exportShelves().none { it.syncKey in keys || it.name in names })
        val withoutShelves = exported()
        check(withoutShelves.categories.isEmpty() && withoutShelves.categoryLinks.isEmpty())
        check(withoutShelves.trackLinks.sortedBy { it.mediaId } == archiveTracks)

        // Recreate the two shelves after other category inserts. Both local IDs and orders change.
        execute("DELETE FROM mangas WHERE _id = ${title("/archive").id}")
        check(restorer.restore(manual, RestoreOptions(), notifyCompletion = false) == 0)
        val recreated = exportShelves()
        checkArchiveShelves(recreated)
        check(recreated.none { it.syncKey in keys && it.id in oldIds })
        val kept = recreated.single { it.name == "Kept shelf" }
        check(defaultCategory.get().toLong() == kept.id)
        check(restorer.restore(saved, RestoreOptions(), notifyCompletion = false) == 0)
        val owner = title("/archive")
        check(chapters(owner).single().bookmark)
        val orders = Injekt.get<GetCategories>().await().associate { it.name to it.order }
        checkArchiveLinks(exported(), orders.getValue("Kept shelf"), orders.getValue("Dropped shelf"))

        // The old name is no longer authoritative. A replay must point to the same renamed shelf.
        defaultCategory.delete()
        check(Injekt.get<RenameCategory>().await(kept.id, "Local shelf") == RenameCategory.Result.Success)
        suspend fun checkRenamed() {
            val all = exportShelves()
            check(all.none { it.name == kept.name })
            val renamed = all.single { it.syncKey == kept.syncKey }
            check(renamed.id == kept.id && renamed.name == "Local shelf" && renamed.revision == kept.revision + 1)
            check(defaultCategory.get().toLong() == kept.id)
        }
        check(restorer.restore(manual, RestoreOptions(), notifyCompletion = false) == 0)
        checkRenamed()
        check(Injekt.get<GetCategories>().await(owner.id).single().id == kept.id)

        // Replaying the older manual file must preserve a subsequent local removal.
        Injekt.get<SetMangaCategories>().awaitStrict(owner.id, emptyList())
        Injekt.get<TrackRepository>().delete(owner.id, 99998)
        repeat(2) {
            check(restorer.restore(manual, RestoreOptions(), notifyCompletion = false) == 0)
            checkRenamed()
            val copy = exported()
            check(copy.categories.isEmpty() && copy.tracking.isEmpty())
            check(copy.categoryLinks.size == 2 && copy.categoryLinks.all { it.removed && it.revision == 4L })
            check(copy.trackLinks.sortedBy { it.mediaId } == archiveTracks.map { it.copy(removed = true, revision = 4) })
        }
    }
}
// KMK <--
