package eu.kanade.tachiyomi.r7a

import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryLink
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupTrackLink
import eu.kanade.tachiyomi.data.backup.models.BackupTracking
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.SyncWorkPolicy
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import eu.kanade.tachiyomi.data.sync.service.SyncHttpPolicy
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.URL
import java.util.Date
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

    private val client = OkHttpClient.Builder().followRedirects(false).build()

    private suspend fun published(): Backup {
        val request = Request.Builder().url("$host/api/sync/content")
            .header("X-API-Token", "synthetic-sync-credential").build()
        val (stored) = SyncHttpPolicy.pull(client.newCall(request), Injekt.get<ProtoBuf>(), SyncHttpPolicy.Protocol.SYNCYOMI) {}
        return checkNotNull(stored?.backup)
    }

    @Test
    fun sendFirstSnapshot() = runBlocking(Dispatchers.IO) {
        configure()
        seed(100, 3)
        seed(null, 2, "/excluded-entry")
        check(owner("/excluded-entry")?.favorite == false)
        val store = Injekt.get<PreferenceStore>()
        store.getString("reader_fixture", "").set("portable")
        store.getString(Preference.privateKey("track_token_99999"), "").set("legacy-marker")
        store.getString("connection_google_drive_access_token", "").set("access-one")
        store.getString("pref_connections_password_42", "").set("dav-fixture")
        store.getString("webdav_password", "").set("dav-fixture")
        sync.setSyncSettings(sync.getSyncSettings().copy(appSettings = true, privateSettings = false))
        exchange()
        check(store.getString(Preference.appStateKey("unique_device_id"), "").get().isEmpty())
        // Inspect what was actually stored by the server, including a positive control.
        val received = published()
        val keys = received.backupPreferences.map { it.key }
        check("reader_fixture" in keys && "pref_connections_password_42" !in keys && "webdav_password" !in keys)
        check(keys.none { Preference.isPrivate(it) || Preference.isAppState(it) || it.startsWith("connection_") || it.startsWith("sync_") })
        check(received.backupSourcePreferences.isEmpty())
        sync.setSyncSettings(sync.getSyncSettings().copy(appSettings = false))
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
        // KMK --> The fixture commits and drops the PUT reply. Verify by reading it back before local apply.
        sync.clientHost().set("$host/lost")
        exchange()
        check(sync.lastSyncTimestamp().get() > stamp && owner()?.favorite == false)
        // KMK <--
        sync.clientHost().set(host)
        exchange()
        check(owner()?.favorite == false)
    }

    @Test
    fun replayAndReAdd() = runBlocking(Dispatchers.IO) {
        configure()
        // KMK --> The previous profile removed this title at 200 and reset its chapter.
        seed(200, 3)
        val local = checkNotNull(owner())
        val stamp = sync.lastSyncTimestamp().get()
        val tied = manager.syncData { }
        check(tied.conflictTitles == 1 && tied.favoriteConflicts == 1 && tied.duplicateRows == 0)
        check(sync.lastSyncTimestamp().get() == stamp)
        check(owner()?.favorite == true && owner()?.favoriteModifiedAt == 200L)
        check(Injekt.get<GetChaptersByMangaId>().awaitStrict(local.id).single().bookmark)
        // Replay an older local clock. The cloud removal must still exist.
        db.await(true) { mangasQueries.setFavoriteModifiedAt(100L, local.id) }
        // KMK <--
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
        // Exercise the actual graph, not a standalone job with synthetic tags. Keep the second
        // stage offline by selecting a title outside the fixture library.
        suspend fun waitForRelease() = withTimeout(10000) {
            while (RestoreMutationGate.mutex.isLocked) delay(50)
        }
        val chain = "LibraryUpdate-manual"
        suspend fun graph() = work.getWorkInfosForUniqueWork(chain).await()
        waitForRelease()
        val stamp = sync.lastSyncTimestamp().get()
        check(LibraryUpdateJob.startNow(context, mangaIds = listOf(Long.MAX_VALUE)))
        withTimeout(20000) {
            while (true) {
                val nodes = graph()
                if (nodes.any { SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE in it.tags && it.state == WorkInfo.State.RUNNING } &&
                    nodes.any { chain in it.tags && it.state == WorkInfo.State.BLOCKED }
                ) {
                    break
                }
                delay(50)
            }
        }
        SyncDataJob.stop(context)
        withTimeout(15000) {
            while (graph().any { !it.state.isFinished }) delay(50)
        }
        check(graph().size == 2 && graph().all { it.state == WorkInfo.State.CANCELLED })
        check(sync.lastSyncTimestamp().get() == stamp)
        waitForRelease()

        sync.clientHost().set(host)
        SyncDataJob.startNow(context, manual = true)
        withTimeout(30000) {
            while (work.getWorkInfosForUniqueWork(SyncWorkPolicy.TAG_MANUAL).await().none { it.state == WorkInfo.State.SUCCEEDED }) delay(100)
        }
        check(sync.lastSyncTimestamp().get() > stamp)
        check(LibraryUpdateJob.startNow(context, mangaIds = listOf(Long.MAX_VALUE)))
        withTimeout(30000) {
            while (graph().any { !it.state.isFinished }) delay(100)
        }
        val completed = graph().filter { it.state == WorkInfo.State.SUCCEEDED }
        check(completed.size == 2 && completed.any { SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE in it.tags })
        check(work.getWorkInfosForUniqueWork(name).await().count { !it.state.isFinished } == 1)
        // Use the final profile only, after all work chains have settled. No further profile consumes its data.
        try {
            verifyRepeatedSelections()
        } finally {
            sync.syncService().set(SyncManager.SyncService.NONE.value)
            SyncDataJob.setupTask(context)
        }
    }

    private suspend fun verifyRepeatedSelections() {
        val full = sync.getSyncSettings().copy(
            readEntries = true,
            categories = true,
            chapters = true,
            history = true,
            tracking = true,
            customInfo = true,
        )
        sync.setSyncSettings(full)
        val key = "5".repeat(32)
        val categories = listOf(BackupCategory("Repeated", order = 1, id = 7, syncKey = key, revision = 7))
        CategoriesRestorer()(categories)
        MangaRestorer(true).restore(
            BackupManga(
                source, "/repeat", "Repeated", version = 4, favoriteModifiedAt = 500,
                categories = listOf(1), customTitle = "Edited", customModifiedAt = 501,
                chapters = listOf(BackupChapter("/c", "One", read = true, bookmark = true, version = 2, bookmarkVersion = 3)),
                history = listOf(BackupHistory("/c", 50000, 200, listOf(BackupReadingSession("repeat", 50000, 150)))),
                tracking = listOf(BackupTracking(99999, 3, mediaId = 11, title = "Fixture", lastChapterRead = 4F)),
                categoryLinks = listOf(BackupCategoryLink(1, 3, false)),
                trackLinks = listOf(BackupTrackLink(99999, 11, 3, false), BackupTrackLink(99999, 22, 4, true)),
            ),
            categories,
        )
        MangaRestorer(true).restore(
            BackupManga(
                source,
                "/unlinked",
                "Unlinked",
                version = 4,
                favoriteModifiedAt = 500,
                categoryLinks = listOf(BackupCategoryLink(1, 4, true)),
                trackLinks = listOf(BackupTrackLink(99999, 11, 4, true)),
            ),
            categories,
        )
        exchange()
        val title = checkNotNull(owner("/repeat"))
        val id = title.id
        val saved = MangaBackupCreator()(listOf(title), BackupOptions()).single()
        check(saved.history.single().readingSessions.single().id == "repeat")
        check(saved.categories.isNotEmpty() && saved.chapters.single().bookmark && saved.chapters.single().bookmarkVersion == 3L)
        val outside = checkNotNull(owner("/selected-entry"))
        check(!outside.favorite && Injekt.get<GetChaptersByMangaId>().awaitStrict(outside.id).single().read)
        val edits = Injekt.get<GetCustomMangaInfo>()
        val revision = checkNotNull(edits.getRevisionStrict(id))
        check(revision.title == "Edited" && revision.modifiedAtMillis == 501L)
        suspend fun progress() = Injekt.get<GetTracks>().awaitStrict(id).single().lastChapterRead
        check(progress() == 4.0)
        val driver = Injekt.get<SqlDriver>()
        val tables = listOf(
            "mangas", "chapters", "history", "reading_sessions", "manga_sync", "categories", "mangas_categories",
            "category_identity", "category_id_reservation", "category_link_state", "track_link_state",
        )
        val operations = listOf("INSERT", "UPDATE", "DELETE")
        fun sql(statement: String) {
            driver.execute(null, statement, 0).value
        }
        suspend fun writes() = db.await {
            driver.executeQuery(null, "SELECT coalesce(group_concat(event), '') FROM sync_write_probe", { rows ->
                check(rows.next().value)
                QueryResult.Value(checkNotNull(rows.getString(0)))
            }, 0).value
        }
        val removedId = checkNotNull(owner("/unlinked")).id
        val ids = listOf(id, removedId)
        suspend fun checkLinks(categoryRevision: Long, trackRevision: Long, shelfRevision: Long = 7) = db.await {
            val definition = category_identityQueries.getIdentities().executeAsList().single { it.sync_key == key }
            check(definition.revision == shelfRevision)
            val categoriesByOwner = sync_linksQueries.getCategoryLinks(ids).executeAsList().associateBy { it.manga_id }
            val tracksByMedia = sync_linksQueries.getTrackLinks(ids).executeAsList().associateBy { it.manga_id to it.remote_id }
            val previous = tracksByMedia.getValue(id to 22L)
            check(previous.sync_id == 99999L && previous.removed && previous.revision == trackRevision + 1)
            for (owner in ids) {
                val removed = owner == removedId
                val offset = if (removed) 1L else 0L
                val category = categoriesByOwner.getValue(owner)
                check(category.category_id == definition.category_id)
                check(category.removed == removed && category.revision == categoryRevision + offset)
                val track = tracksByMedia.getValue(owner to 11L)
                check(track.sync_id == 99999L && track.removed == removed && track.revision == trackRevision + offset)
            }
        }
        checkLinks(3, 3)
        // Database triggers cover all pooled connections and detect UPDATE even when values are unchanged.
        db.await(true) {
            sql("CREATE TABLE sync_write_probe(event TEXT NOT NULL)")
            for (table in tables) {
                for (op in operations) {
                    sql(
                        "CREATE TRIGGER probe_${table}_$op AFTER $op ON $table " +
                            "BEGIN INSERT INTO sync_write_probe VALUES ('${table}_$op'); END",
                    )
                }
            }
        }
        try {
            for (mask in 0 until 64) {
                val selected = full.copy(
                    readEntries = mask and 1 != 0,
                    categories = mask and 2 != 0,
                    chapters = mask and 4 != 0,
                    history = mask and 8 != 0,
                    tracking = mask and 16 != 0,
                    customInfo = mask and 32 != 0,
                )
                sync.setSyncSettings(selected)
                check(sync.getSyncSettings() == selected)
                val stages = mutableSetOf<SyncStage>()
                val result = manager.syncData { stages += it }
                check(result.conflictTitles == 0 && result.deferredHistory == 0)
                check(SyncStage.LOCAL_RESTORE in stages && SyncStage.FINALIZE in stages)
                val changes = writes()
                check(changes.isEmpty()) { "Unchanged sync mask $mask wrote $changes" }
                check(edits.getRevisionStrict(id) == revision)
            }
            // Replace only the clocks with an older copy during each guard. The values themselves are unchanged.
            suspend fun staleDuring(stage: SyncStage, table: String, rows: Int, where: String = "manga_id IN ($id, $removedId)") {
                val stamp = sync.lastSyncTimestamp().get()
                val failure = runCatching {
                    manager.syncData { step ->
                        if (stage == step) sql("UPDATE $table SET revision = revision - 2 WHERE $where")
                    }
                }.exceptionOrNull()
                check(failure is IllegalStateException && failure.message == "Local sync state changed; retry required")
                check(sync.lastSyncTimestamp().get() == stamp)
                check(writes().split(',') == List(rows) { "${table}_UPDATE" })
                db.await(true) { sql("DELETE FROM sync_write_probe") }
            }
            staleDuring(SyncStage.PRE_UPLOAD_CHECK, "category_identity", rows = 1, where = "sync_key = '$key'")
            staleDuring(SyncStage.PRE_UPLOAD_CHECK, "category_link_state", rows = 2)
            staleDuring(SyncStage.POST_UPLOAD_CHECK, "track_link_state", rows = 3)
            // Disabled sections must retain both the cloud copy and the older local revisions.
            sync.setSyncSettings(full.copy(categories = false, tracking = false))
            exchange()
            checkLinks(1, 1, shelfRevision = 5)
            check(writes().isEmpty())
            sync.setSyncSettings(full.copy(tracking = false))
            exchange()
            checkLinks(3, 1)
            check("track_link_state" !in writes() && "mangas_categories" !in writes())
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            sync.setSyncSettings(full.copy(categories = false))
            exchange()
            checkLinks(3, 3)
            check("category_link_state" !in writes() && "manga_sync" !in writes())
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            sync.setSyncSettings(full)
            exchange()
            checkLinks(3, 3)
            check(writes().isEmpty())

            // The value and progress already match. Only the independent revision from the server is newer.
            suspend fun release() = Injekt.get<GetChaptersByMangaId>().awaitStrict(id).single()
            val before = release()
            db.await(true) {
                sql("UPDATE chapters SET bookmark_version = 1 WHERE _id = ${before.id}")
                sql("DELETE FROM sync_write_probe")
            }
            sync.setSyncSettings(full.copy(chapters = false))
            exchange()
            check(release().bookmarkVersion == 1L && writes().isEmpty())
            sync.setSyncSettings(full)
            exchange()
            val restored = release()
            check(restored.bookmark && restored.bookmarkVersion == 3L && restored.version == before.version)
            check("chapters_UPDATE" in writes().split(','))
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            exchange()
            check(release() == restored && writes().isEmpty())

            // Prove the probe is live and a real change is applied only when tracking is enabled.
            db.await(true) { sql("UPDATE manga_sync SET last_chapter_read = 1 WHERE manga_id = $id") }
            check(writes() == "manga_sync_UPDATE")
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            sync.setSyncSettings(full.copy(tracking = false))
            exchange()
            check(progress() == 1.0 && writes().isEmpty())
            sync.setSyncSettings(full)
            exchange()
            check(progress() == 4.0 && "manga_sync_UPDATE" in writes().split(','))
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            exchange()
            check(writes().isEmpty())

            verifyDefinitionSelection()
            db.await(true) { sql("DELETE FROM sync_write_probe") }
            exchange()
            check(writes().isEmpty()) { "Replaying the removal rewrote category state" }
            checkLinks(3, 3)

            verifyLocalHistoryReset(id, saved) {
                db.await(true) { sql("DELETE FROM sync_write_probe") }
                exchange()
                check(writes().isEmpty())
            }
        } finally {
            db.await(true) {
                for (table in tables) for (op in operations) sql("DROP TRIGGER probe_${table}_$op")
                sql("DROP TABLE sync_write_probe")
            }
        }
    }

    private suspend fun verifyDefinitionSelection() {
        val full = sync.getSyncSettings()
        val excluded = full.copy(categories = false)
        val create = Injekt.get<CreateCategoryWithName>()
        val export = CategoriesBackupCreator()
        check(create.await("Temporary") is CreateCategoryWithName.Result.Success)
        val original = export().single { it.name == "Temporary" }
        check(original.revision == 1L && original.syncKey.matches(Regex("[a-f0-9]{32}")))
        exchange()
        suspend fun checkOriginal(name: String, revision: Long) {
            val snapshot = published()
            val row = snapshot.backupCategories.single { it.syncKey == original.syncKey }
            check(row.name == name && row.revision == revision && snapshot.categoryRemovals.isEmpty())
        }
        checkOriginal("Temporary", 1)
        sync.setSyncSettings(excluded)
        check(Injekt.get<RenameCategory>().await(original.id, "Renamed") == RenameCategory.Result.Success)
        exchange()
        checkOriginal("Temporary", 1)
        check(export().single { it.id == original.id }.let { it.name == "Renamed" && it.revision == 2L && it.syncKey == original.syncKey })
        sync.setSyncSettings(full)
        exchange()
        checkOriginal("Renamed", 2)

        // Reuse the name while this section is disabled. Only the old shelf should be visible to the peer.
        sync.setSyncSettings(excluded)
        check(Injekt.get<DeleteCategory>().await(original.id) == DeleteCategory.Result.Success)
        check(create.await("Renamed") is CreateCategoryWithName.Result.Success)
        val replacement = export().single { it.name == "Renamed" }
        check(replacement.id != original.id && replacement.syncKey != original.syncKey && replacement.revision == 1L)
        exchange()
        checkOriginal("Renamed", 2)
        sync.setSyncSettings(full)
        exchange()
        val uploaded = published()
        check(uploaded.categoryRemovals.single() == BackupCategoryRemoval(original.syncKey, 3))
        check(uploaded.backupCategories.single { it.name == "Renamed" }.syncKey == replacement.syncKey)
        check(export().single { it.name == "Renamed" }.id == replacement.id)
    }

    private suspend fun verifyLocalHistoryReset(id: Long, archived: BackupManga, unchangedExchange: suspend () -> Unit) {
        val history = Injekt.get<HistoryRepository>()
        val original = history.getHistoryByMangaId(id).single()
        val driver = Injekt.get<SqlDriver>()
        suspend fun importArchive() {
            val copy = BackupManga(source, "/repeat", "Repeated", history = archived.history)
            MangaRestorer(false).restore(copy, emptyList())
            check(history.getHistoryByMangaId(id).single() == original)
            check(history.getReadingSessions(setOf(id)).single().sessionId == "repeat")
        }

        // The cloud still has this favorite. Simulate a local cache entry outside our
        // exported owners, so getSyncHistoryState cannot see a clear during exchange.
        sync.setSyncSettings(sync.getSyncSettings().copy(readEntries = false))
        db.await(true) {
            driver.execute(null, "UPDATE mangas SET favorite=0 WHERE _id=$id", 0).value
            driver.execute(null, "UPDATE mangas SET favorite_modified_at=NULL WHERE _id=$id", 0).value
            check(mangasQueries.getSyncHistoryState(0L).executeAsList().none { it.manga_id == id })
        }
        val result = manager.syncData { stage ->
            if (stage == SyncStage.POST_UPLOAD_CHECK) {
                runBlocking { history.resetHistoryByMangaIds(listOf(id)) }
            }
        }
        check(result.deferredHistory == 0 && result.conflictTitles == 0)
        check(owner("/repeat")?.favorite == true)
        val reset = history.getHistoryByMangaId(id).single()
        check(reset.readAt?.time == 0L && reset.readDuration == original.readDuration)
        check(history.getReadingSessions(setOf(id)).isEmpty())
        val current = checkNotNull(owner("/repeat"))
        check(MangaBackupCreator()(listOf(current), BackupOptions(), forSync = true).single().history.isEmpty())
        repeat(2) { exchange() }
        check(history.getHistoryByMangaId(id).single() == reset)
        check(history.getReadingSessions(setOf(id)).isEmpty())
        check(published().backupManga.single { it.url == "/repeat" }.history == archived.history)

        // Explicit restore is allowed and a subsequent sync must leave it intact.
        importArchive()
        exchange()
        check(history.getHistoryByMangaId(id).single() == original)
        check(history.getReadingSessions(setOf(id)).single().sessionId == "repeat")
        // Publish a reading newer than the title clear. Only a chapter-specific clear
        // can now keep this session from coming back during the following exchange.
        delay(10)
        history.recordReadingSession(HistoryUpdate(original.chapterId, Date(), 5L, "after-title-clear"))
        exchange()
        check(history.getReadingSessions(setOf(id)).size == 2)
        check(history.resetHistory(listOf(original.id)))
        unchangedExchange()
        val cleared = history.getHistoryByMangaId(id).single()
        check(cleared.readAt?.time == 0L && cleared.readDuration == original.readDuration + 5L)
        check(history.getReadingSessions(setOf(id)).isEmpty())
        check(history.deleteAllHistory())
        sync.setSyncSettings(sync.getSyncSettings().copy(chapters = false))
        exchange()
        check(history.getHistoryByMangaId(id).isEmpty() && history.getReadingSessions(setOf(id)).isEmpty())
        delay(10)
        val now = System.currentTimeMillis()
        val fresh = BackupReadingSession("after-clear", now, 7L)
        val old = archived.history.single()
        val missing = MangaRestorer(true)
        suspend fun absentChapter(readAt: Long): Int {
            val row = BackupManga(source, "/repeat", "Repeated", history = listOf(BackupHistory("/absent", readAt)))
            missing.restore(row, emptyList())
            return missing.syncDeferredHistoryRows
        }
        check(absentChapter(old.lastRead) == 0)
        check(absentChapter(now) == 1)
        val incoming = old.copy(lastRead = now, readDuration = 207L, readingSessions = old.readingSessions + fresh)
        repeat(2) {
            MangaRestorer(true).restore(BackupManga(source, "/repeat", "Repeated", history = listOf(incoming)), emptyList())
            val received = history.getHistoryByMangaId(id).single()
            check(received.readAt?.time == now && received.readDuration == 7L)
            check(history.getReadingSessions(setOf(id)).single().sessionId == fresh.id)
        }
        exchange()
        check(history.getHistoryByMangaId(id).single().readDuration == 7L)
        check(history.getReadingSessions(setOf(id)).single().sessionId == fresh.id)
    }
}
// KMK <--
