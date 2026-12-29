package eu.kanade.tachiyomi.r7a

import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.models.SyncSettings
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
import eu.kanade.tachiyomi.data.backup.restore.restorers.CategoriesRestorer
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncStage
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import eu.kanade.tachiyomi.data.sync.service.SyncHttpPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.protobuf.ProtoBuf
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Test
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.category.legacyCategoryKey
import tachiyomi.domain.category.interactor.DeleteCategory
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.RenameCategory
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.history.repository.HistoryRepository
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.repository.TrackRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Date
import java.util.concurrent.TimeUnit

// KMK -->
/** Two AVDs run this method concurrently, each with its own database, preferences and Android Keystore. */
class ParallelSyncTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val role = checkNotNull(InstrumentationRegistry.getArguments().getString("peer")).also { check(it == "a" || it == "b") }
    private val first = role == "a"
    private val mixed = when (InstrumentationRegistry.getArguments().getString("clients")) {
        "current" -> false
        "mixed" -> true
        else -> error("Expected a current or mixed pair")
    }
    private val peer = if (first) "b" else "a"
    private val manager = SyncManager(context)
    private val sync = Injekt.get<SyncPreferences>()
    private val db = Injekt.get<DatabaseHandler>()
    private val history = Injekt.get<HistoryRepository>()
    private val chapters = Injekt.get<ChapterRepository>()
    private val categories = Injekt.get<GetCategories>()
    private val library = Injekt.get<LibraryPreferences>()
    private val setCategories = Injekt.get<SetMangaCategories>()
    private val tracks = Injekt.get<TrackRepository>()
    private val fromKey = "1".repeat(32)
    private val toKey = "2".repeat(32)
    private val renamedKey = legacyCategoryKey("Before")
    private val deletedKey = legacyCategoryKey("Retired")
    private val bookmarkUrl = "/bookmarks"
    private val historyUrl = "/retained"
    private val historyChapter = "/retained/1"
    private val oldSessions = listOf(
        BackupReadingSession("before-1", 100_000, 200),
        BackupReadingSession("before-2", 200_000, 300),
    )
    private val base = "http://127.0.0.1:18673"
    private val http = OkHttpClient.Builder().followRedirects(false).retryOnConnectionFailure(false)
        .callTimeout(100, TimeUnit.SECONDS).readTimeout(95, TimeUnit.SECONDS).build()
    private val source = 7551234L
    private val options = SyncSettings(
        appSettings = false,
        extensionStores = false,
        sourceSettings = false,
        tracking = false,
        customInfo = false,
        categories = false,
        savedSearchesFeeds = false,
    )

    private suspend fun owner(url: String = "/work") = Injekt.get<GetMangaByUrlAndSourceId>().await(url, source)

    private suspend fun chapter() = Injekt.get<GetChaptersByMangaId>().awaitStrict(checkNotNull(owner()).id).single()

    private suspend fun bookmarkChapter(number: Int = 1) =
        checkNotNull(chapters.getChapterByUrlAndMangaId("$bookmarkUrl/$number", checkNotNull(owner(bookmarkUrl)).id))

    private suspend fun markWhilePeerReads(restorer: MangaRestorer) {
        restorer.restore(
            BackupManga(
                source,
                bookmarkUrl,
                "Bookmarks",
                version = 1,
                favoriteModifiedAt = 125,
                chapters = listOf(
                    BackupChapter("$bookmarkUrl/1", "One", version = 1),
                    BackupChapter("$bookmarkUrl/2", "Two", version = 1),
                ),
            ),
            emptyList(),
        )
        val id = bookmarkChapter().id
        if (first) {
            // More bookmark actions than page turns must not beat the other reader's progress.
            for (mark in listOf(true, false, true)) chapters.update(ChapterUpdate(id, bookmark = mark))
            check(bookmarkChapter().let { it.bookmark && it.bookmarkVersion == 3L && it.version == 1L })
            chapters.update(ChapterUpdate(bookmarkChapter(2).id, bookmark = true))
        } else {
            chapters.update(ChapterUpdate(id, lastPageRead = 7))
            check(bookmarkChapter().let { !it.bookmark && it.bookmarkVersion == 0L && it.version == 2L })
        }
    }

    private suspend fun unmarkWhilePeerReads(): Boolean {
        val row = bookmarkChapter()
        check(row.bookmark && row.bookmarkVersion == 3L)
        // An older test APK never turned to page 7. Future mixed pairs may both support the new field.
        val legacyPeer = first && mixed && row.lastPageRead == 0L
        if (!legacyPeer) check(row.lastPageRead == 7L && row.version == 2L)
        if (!first || legacyPeer) chapters.update(ChapterUpdate(row.id, bookmark = false))
        val untouched = bookmarkChapter(2)
        check(untouched.bookmark && untouched.bookmarkVersion == 1L && untouched.version == 1L)
        if (first) {
            // Page turns on chapter one must not help the removal on chapter two win a legacy tie.
            for (page in 8L..10L) chapters.update(ChapterUpdate(row.id, lastPageRead = page, read = page == 10L))
            chapters.update(ChapterUpdate(untouched.id, bookmark = false))
        }
        return legacyPeer
    }

    private fun checkPublishedBookmarks(releases: List<BackupChapter>, legacyWriter: Boolean) {
        val read = releases.single { it.url == "$bookmarkUrl/1" }
        check(!read.bookmark && read.read && read.lastPageRead == 10L)
        check(read.bookmarkVersion == if (legacyWriter) 0L else 4L)
        // Legacy B reasserts its old true on tied progress. A must retain and republish the removal.
        val untouched = releases.single { it.url == "$bookmarkUrl/2" }
        check(!untouched.read && untouched.lastPageRead == 0L && untouched.version == 1L)
        check(untouched.bookmark == legacyWriter && untouched.bookmarkVersion == if (legacyWriter) 0L else 2L)
    }

    private fun barrier(name: String) {
        val request = Request.Builder().url("$base/barrier/$name/$role").build()
        http.newCall(request).execute().use { check(it.code == 204) { "Failed rendezvous $name" } }
    }

    private suspend fun exchange() {
        val result = manager.syncData { }
        check(result.conflictTitles == 0 && result.deferredHistory == 0)
        check(sync.lastSyncTimestamp().get() > 0)
    }

    private suspend fun race(round: String, writesFirst: Boolean) {
        val stamp = sync.lastSyncTimestamp().get()
        var reached = false
        val attempt = runCatching {
            manager.syncData { stage ->
                if (stage == SyncStage.PRE_UPLOAD_CHECK) {
                    check(!reached)
                    reached = true
                    // Both real GETs completed. Keep the second PUT pending until the first one is committed.
                    barrier("$round-read")
                    if (!writesFirst) barrier("$round-written")
                }
            }
        }
        check(reached)
        if (writesFirst) {
            val result = attempt.getOrThrow()
            check(result.conflictTitles == 0 && result.deferredHistory == 0)
            barrier("$round-written")
        } else {
            // The host separately checks the exact 412, request origin, sequence and stale validator.
            check(attempt.isFailure && sync.lastSyncTimestamp().get() == stamp)
            exchange()
        }
        barrier("$round-retried")
    }

    @Test
    fun interleavedExchange() = runBlocking(Dispatchers.IO) {
        check(owner() == null && sync.lastSyncTimestamp().get() == 0L)
        sync.setSyncSettings(options.copy(readEntries = first))
        sync.clientHost().set("$base/shared/$role")
        sync.clientAPIKey().set("synthetic-sync-credential")
        sync.syncService().set(SyncManager.SyncService.SYNCYOMI.value)
        val restorer = MangaRestorer(true)
        // Only A has this history-only owner. Database IDs and selection options intentionally differ.
        if (first) {
            restorer.restore(
                BackupManga(
                    source,
                    "/outside",
                    "Outside",
                    favorite = false,
                    chapters = listOf(BackupChapter("/outside/1", "Outside 1", read = true, version = 2)),
                ),
                emptyList(),
            )
        }
        // Persist divergent synthetic event clocks without changing the system clock or TLS time.
        restorer.restore(
            BackupManga(
                source,
                "/work",
                "Shared",
                favoriteModifiedAt = 100,
                version = 3,
                chapters = listOf(BackupChapter("/one", "One", read = true, bookmark = true, version = 3)),
            ),
            emptyList(),
        )
        if (first) {
            // A separate favorite can travel to B even when the older APK excludes non-library entries.
            restorer.restore(
                BackupManga(
                    source,
                    historyUrl,
                    "Reading",
                    favoriteModifiedAt = 150,
                    version = 1,
                    chapters = listOf(BackupChapter(historyChapter, "Reading 1", read = true, bookmark = true, version = 1)),
                    history = listOf(BackupHistory(historyChapter, 200_000, 500, oldSessions)),
                ),
                emptyList(),
            )
            exchange()
            // A has newer title content while B has the later favorite action and chapter change.
            restorer.restore(BackupManga(source, "/work", "Shared", favoriteModifiedAt = 100, version = 11), emptyList())
        } else {
            restorer.restore(
                BackupManga(
                    source,
                    "/work",
                    "Shared",
                    favoriteModifiedAt = 100,
                    version = 9,
                    chapters = listOf(BackupChapter("/one", "One", read = false, bookmark = false, version = 9)),
                ),
                emptyList(),
            )
            val local = checkNotNull(owner())
            db.await(true) {
                applyRemoteRemoval(local, local, BackupManga(source, "/work", favorite = false, favoriteModifiedAt = 200))
            }
            check(owner("/outside") == null && !chapter().read && !chapter().bookmark)
        }
        markWhilePeerReads(restorer)
        barrier("seeded")
        race("removal", first)

        if (first) {
            val local = checkNotNull(owner())
            check(local.favorite && chapter().bookmark)
            db.await(true) { mangasQueries.setFavoriteModifiedAt(200L, local.id) }
            val stamp = sync.lastSyncTimestamp().get()
            val conflict = manager.syncData { }
            check(conflict.favoriteConflicts == 1 && sync.lastSyncTimestamp().get() == stamp)
            check(owner()?.favorite == true && chapter().bookmark)
            db.await(true) { mangasQueries.setFavoriteModifiedAt(100L, local.id) }
            exchange()
        }
        barrier("removed")
        check(owner()?.favorite == false && owner()?.favoriteModifiedAt == 200L)
        if (!first) {
            check(owner("/outside") == null)
            sync.setSyncSettings(options.copy(readEntries = true))
            exchange()
            check(owner("/outside")?.favorite == false)
        } else {
            // Restore just the favorite. Only B has the chapter reset, so A must obtain it through sync.
            restorer.restore(BackupManga(source, "/work", "Shared", favoriteModifiedAt = 300, version = 12), emptyList())
            check(chapter().read && chapter().bookmark)
            val local = checkNotNull(owner())
            check(local.ogDescription == null)
            // A local NULL transition must advance the version exactly once before the stale PUT and retry.
            val driver = Injekt.get<SqlDriver>()
            db.await(true) {
                repeat(2) {
                    driver.execute(null, "UPDATE mangas SET description='Revised' WHERE _id=${local.id}", 0).value
                }
            }
            check(owner()?.version == local.version + 1L && owner()?.ogDescription == "Revised")
        }
        val legacyPeer = unmarkWhilePeerReads()
        barrier("readded")
        race("return", !first)
        if (!first) exchange()
        barrier("converged")
        check(owner()?.favorite == true && owner()?.favoriteModifiedAt == 300L)
        check(!chapter().read && !chapter().bookmark && chapter().version == 9L)
        val stableOwner = checkNotNull(owner())
        check(stableOwner.ogDescription == "Revised")
        val stableChapter = chapter()
        val stableBookmark = bookmarkChapter()
        check(!stableBookmark.bookmark && stableBookmark.bookmarkVersion == 4L)
        check(stableBookmark.read && stableBookmark.lastPageRead == 10L)
        val stableRemoval = bookmarkChapter(2)
        check(!stableRemoval.bookmark && stableRemoval.bookmarkVersion == 2L && stableRemoval.version == 1L)
        val historyOwner = checkNotNull(owner(historyUrl)).id
        val historyChapterId = Injekt.get<GetChaptersByMangaId>().awaitStrict(historyOwner).single().id
        checkLocalHistory(historyOwner, historyChapterId, oldSessions, 500)
        if (first) history.resetHistoryByMangaIds(listOf(historyOwner))
        val clearedAt = System.currentTimeMillis()
        val retained = if (first) emptyList() else oldSessions
        checkLocalHistory(historyOwner, historyChapterId, retained, 500)
        // Use the existing round trips. Older B does not have these fixtures or know about shelf identities.
        if (!mixed) seedDefinitions()
        var originalId = 0L
        val elapsed = mutableListOf<Long>()
        for (i in 0 until 3) {
            if (first) {
                val fromB = pull("shared/$role").backupManga.single { it.url == bookmarkUrl }
                checkPublishedBookmarks(fromB.chapters, legacyPeer)
            } else {
                barrier("repeat-$i")
            }
            if (!mixed && i == 1) editDefinitions(originalId)
            val before = SystemClock.elapsedRealtime()
            exchange()
            elapsed += SystemClock.elapsedRealtime() - before
            if (!mixed) {
                if (i == 0) {
                    val initial = categories.await(checkNotNull(owner("/shelves")).id)
                    check(initial.map { it.name }.toSet() == setOf("Before", "Retired"))
                    originalId = initial.single { it.name == "Before" }.id
                } else {
                    checkDefinitions(originalId, page = if (first && i == 1) 0L else 6L)
                }
            }
            check(owner() == stableOwner && chapter() == stableChapter)
            check(bookmarkChapter() == stableBookmark && bookmarkChapter(2) == stableRemoval)
            checkLocalHistory(historyOwner, historyChapterId, retained, 500)
            if (first) {
                // B is still waiting, so this is exactly A's upload.
                val shared = pull("shared/$role").backupManga
                checkSharedHistory(shared, oldSessions, 500)
                checkPublishedBookmarks(shared.single { it.url == bookmarkUrl }.chapters, legacyWriter = false)
                barrier("repeat-$i")
            }
            barrier("measured-$i")
        }
        val localTime = System.currentTimeMillis().coerceAtLeast(clearedAt + 1L)
        if (first) history.recordReadingSession(HistoryUpdate(historyChapterId, Date(localTime), 700, "after"))
        // Reuse the normal exchange in both directions. The old B test has no extra rendezvous.
        val legacyLinks = categoryMoveAndRebind()
        val newTime = if (first) localTime else checkNotNull(history.getHistoryByMangaId(historyOwner).single().readAt).time
        check(newTime > oldSessions.last().endedAtMillis)
        val fresh = BackupReadingSession("after", newTime, 700)
        checkLocalHistory(historyOwner, historyChapterId, retained + fresh, 1_200)
        val peerSessions = if (first) oldSessions + fresh else listOf(fresh)
        selectionMatrix(peerSessions, legacyPeer, legacyLinks)
        Log.i("R7A-check", "history reset PASS local_sessions=${retained.size + 1} peer_sessions=${peerSessions.size}")
        File(context.filesDir, "peer-result.txt").writeText("peer=$role masks=64 repeat_ms=${elapsed.joinToString(",")}\n")
    }

    private suspend fun seedDefinitions() {
        sync.setSyncSettings(options.copy(readEntries = true, categories = true))
        // Same local ID, order and name on both devices. Each shelf owns a different favorite.
        val independent = BackupCategory("Independent", 1, id = 7, syncKey = role.repeat(32), revision = 1)
        // Two installations upgraded from #228 already have the other two shelves in different orders.
        val shelves = listOf(
            independent,
            BackupCategory("Before", order = if (first) 2 else 3, id = 8),
            BackupCategory("Retired", order = if (first) 3 else 2, id = 9),
        )
        CategoriesRestorer()(shelves)
        suspend fun link(url: String, names: Set<String>) {
            MangaRestorer(true).restore(
                BackupManga(
                    source,
                    url,
                    "Shelves",
                    version = 1,
                    favoriteModifiedAt = 380,
                    chapters = listOf(BackupChapter("$url/1", "One", version = 1)),
                ),
                emptyList(),
            )
            val ids = categories.await().filter { it.name in names }.map { it.id }
            check(ids.size == names.size)
            setCategories.awaitStrict(checkNotNull(owner(url)).id, ids)
        }
        link("/independent-$role", setOf("Independent"))
        if (first) link("/shelves", setOf("Before", "Retired"))
    }

    private suspend fun editDefinitions(originalId: Long) {
        val id = checkNotNull(owner("/shelves")).id
        val retired = categories.await(id).single { it.name == "Retired" }
        library.defaultCategory().set(retired.id.toInt())
        library.updateCategories().set(setOf(retired.id.toString(), originalId.toString()))
        if (first) {
            check(Injekt.get<RenameCategory>().await(originalId, "After") == RenameCategory.Result.Success)
            check(Injekt.get<DeleteCategory>().await(retired.id) == DeleteCategory.Result.Success)
        } else {
            // Read on B's stale copy after A has already published the rename and deletion.
            val row = Injekt.get<GetChaptersByMangaId>().awaitStrict(id).single()
            chapters.update(ChapterUpdate(row.id, lastPageRead = 6))
        }
    }

    private suspend fun checkDefinitions(originalId: Long, page: Long) {
        val title = checkNotNull(owner("/shelves"))
        check(title.favorite && Injekt.get<GetChaptersByMangaId>().awaitStrict(title.id).single().lastPageRead == page)
        check(library.defaultCategory().get() == -1 && library.updateCategories().get() == setOf(originalId.toString()))
        check(categories.await(title.id).single().let { it.id == originalId && it.name == "After" })
        val identities = db.await { category_identityQueries.getIdentities().executeAsList().associateBy { it.sync_key } }
        check(identities.getValue(renamedKey).let { it.category_id == originalId && it.revision == 2L })
        check(identities.getValue(deletedKey).let { it.category_id == null && it.revision == 2L })
        val shelves = categories.await()
        check(shelves.none { it.name == "Before" || it.name == "Retired" })
        val names = listOf("a", "b").map { device ->
            val independent = categories.await(checkNotNull(owner("/independent-$device")).id).single()
            check(independent.id == identities.getValue(device.repeat(32)).category_id)
            independent.name
        }
        check(names == listOf("Independent", "Independent (2)"))
    }

    private suspend fun seedLinks(url: String): Long {
        MangaRestorer(true).restore(
            BackupManga(
                source,
                url,
                "Links",
                version = 1,
                favoriteModifiedAt = 405,
                chapters = listOf(BackupChapter("$url/1", "One", version = 1)),
            ),
            emptyList(),
        )
        val id = checkNotNull(owner(url)).id
        val from = categories.await().single { it.name == "From" }.id
        setCategories.awaitStrict(id, listOf(from))
        val track = BackupTracking(99999, 3, mediaId = 44, title = "Links").getTrackImpl().copy(mangaId = id)
        tracks.insert(track)
        if (!first) {
            val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(id).single()
            for (page in 1L..2L) chapters.update(ChapterUpdate(chapter.id, lastPageRead = page))
            // Updating progress must not create a new association or block a concurrent unlink.
            tracks.insert(track.copy(lastChapterRead = 5.0))
        }
        return id
    }

    private suspend fun disconnect(id: Long) {
        setCategories.awaitStrict(id, emptyList())
        tracks.delete(id, 99999)
        check(categories.await(id).isEmpty() && tracks.getTracksByMangaId(id).isEmpty())
    }

    private suspend fun categoryMoveAndRebind(): Boolean {
        sync.setSyncSettings(options.copy(readEntries = true, categories = true, tracking = true))
        // Orders and IDs for the same two names are deliberately reversed on B.
        val shelves = listOf(
            BackupCategory("Move-$role", order = 1, id = 7),
            BackupCategory("From", order = if (first) 2 else 3, id = 8, syncKey = fromKey, revision = 1),
            BackupCategory("To", order = if (first) 3 else 2, id = 9, syncKey = toKey, revision = 1),
        )
        CategoriesRestorer()(shelves)
        suspend fun attach(remote: Long, version: Long) {
            MangaRestorer(true).restore(
                BackupManga(
                    source,
                    "/binding",
                    "Binding",
                    favoriteModifiedAt = 400,
                    version = version,
                    categories = listOf(1),
                    tracking = listOf(BackupTracking(99999, 3, mediaId = remote, title = "Fixture")),
                ),
                shelves,
            )
        }
        attach(if (first) 11 else 22, if (first) 1 else 2)
        val id = checkNotNull(owner("/binding")).id
        suspend fun binding() = Injekt.get<GetTracks>().awaitStrict(id).single().remoteId
        check(categories.await(id).single().name == "Move-$role")
        val moved = seedLinks("/moved")
        val cleared = seedLinks("/cleared")
        val relinked = seedLinks("/relinked")
        if (first) {
            // An explicit replacement names the old media. The other client is still reading 44.
            val replacement = BackupTracking(99999, 7, mediaId = 55, title = "Replacement", lastChapterRead = 2F)
            tracks.insert(replacement.getTrackImpl().copy(mangaId = relinked))
            val from = categories.await(moved).single().id
            val to = categories.await().single { it.name == "To" }.id
            check(setCategories.awaitIfUnchanged(moved, source, "/moved", setOf(from), listOf(to)))
            check(!setCategories.awaitIfUnchanged(moved, source, "/moved", setOf(from), emptyList()))
            disconnect(cleared)
            // B receives this active binding. A removes it before reading B's stale snapshot.
            val stale = seedLinks("/stale")
            exchange()
            disconnect(stale)
        }
        barrier("binding-created")
        if (!first) {
            val stamp = sync.lastSyncTimestamp().get()
            val failure = runCatching { manager.syncData() }.exceptionOrNull()
            check(failure is IllegalStateException && failure.message == "Conflicting tracker binding")
            check(sync.lastSyncTimestamp().get() == stamp && binding() == 22L)
            check(tracks.getTracksByMangaId(relinked).single().let { it.remoteId == 44L && it.lastChapterRead == 5.0 })
            // Reconcile the old, unversioned fixture without synthesizing a new user action.
            db.await(true) { manga_syncQueries.delete(id, 99999L) }
            attach(11, 3)
            exchange()
        }
        barrier("binding-reconciled")
        val legacyLinks = if (first) {
            val previous = pull("shared/$role")
            val stale = previous.backupManga.single { it.url == "/stale" }
            check(stale.categories.size == 1 && stale.tracking.single().mediaId == 44L)
            // The #226 test never turns these pages and its writer drops unknown link fields.
            val legacy = mixed && previous.backupManga.single { it.url == "/moved" }.chapters.single().lastPageRead == 0L
            check(stale.categoryLinks.isEmpty() == legacy && stale.trackLinks.isEmpty() == legacy)
            checkPublishedLinks(previous, sync.getSyncSettings(), legacyWriter = legacy)
            checkSharedKeys(previous, allowLegacy = mixed)
            exchange()
            val local = checkNotNull(owner("/stale")).id
            check(categories.await(local).isEmpty() && tracks.getTracksByMangaId(local).isEmpty())
            val current = pull("shared/$role")
            checkPublishedLinks(current, sync.getSyncSettings(), legacyWriter = false)
            // A #228 writer strips both keys. A must still republish the original identities.
            checkSharedKeys(current)
            val sent = current.backupManga.single { it.url == "/stale" }
            check(sent.categories.isEmpty() && sent.tracking.isEmpty())
            check(sent.categoryLinks.single().let { it.removed && it.revision == 2L })
            check(sent.trackLinks.single() == BackupTrackLink(99999, 44, 2, true))
            legacy
        } else {
            false
        }
        check(binding() == 11L)
        check(categories.await(id).single().name == "Move-b")
        check(categories.await(moved).single().name == "To")
        check(categories.await(cleared).isEmpty() && tracks.getTracksByMangaId(cleared).isEmpty())
        suspend fun page(owner: Long) = Injekt.get<GetChaptersByMangaId>().awaitStrict(owner).single().lastPageRead
        val expectedPage = if (legacyLinks) 0L else 2L
        check(page(moved) == expectedPage && page(cleared) == expectedPage && page(relinked) == expectedPage)
        check(tracks.getTracksByMangaId(relinked).single().let { it.remoteId == 55L && it.lastChapterRead == 2.0 })
        val track = tracks.getTracksByMangaId(moved).single()
        check(track.remoteId == 44L && track.lastChapterRead == if (legacyLinks) 0.0 else 5.0)
        barrier("moved")
        return legacyLinks
    }

    private fun checkSharedKeys(data: Backup, allowLegacy: Boolean = false) {
        val from = data.backupCategories.single { it.name == "From" }
        val to = data.backupCategories.single { it.name == "To" }
        if (allowLegacy && from.syncKey.isEmpty()) {
            check(from.revision == 0L && to.syncKey.isEmpty() && to.revision == 0L)
        } else {
            check(from.syncKey == fromKey && from.revision == 1L)
            check(to.syncKey == toKey && to.revision == 1L)
        }
    }

    private fun checkPublishedLinks(data: Backup, selected: SyncSettings, legacyWriter: Boolean) {
        val moved = data.backupManga.single { it.url == "/moved" }
        val cleared = data.backupManga.single { it.url == "/cleared" }
        val relinked = data.backupManga.single { it.url == "/relinked" }
        check(cleared.categories.isEmpty() && cleared.tracking.isEmpty())
        if (selected.categories) {
            val from = data.backupCategories.single { it.name == "From" }.order
            val to = data.backupCategories.single { it.name == "To" }.order
            check(moved.categories == listOf(to))
            if (!legacyWriter) {
                val removed = BackupCategoryLink(from, 2, true)
                check(moved.categoryLinks.sortedBy { it.removed } == listOf(BackupCategoryLink(to, 1, false), removed))
                check(cleared.categoryLinks.single() == removed)
            }
        } else {
            check(moved.categories.isEmpty())
        }
        if (!selected.categories || legacyWriter) check(moved.categoryLinks.isEmpty() && cleared.categoryLinks.isEmpty())
        if (selected.tracking) {
            check(moved.tracking.single().mediaId == 44L)
            check(relinked.tracking.single().let { it.syncId == 99999 && it.mediaId == 55L && it.lastChapterRead == 2F })
        } else {
            check(moved.tracking.isEmpty() && relinked.tracking.isEmpty())
        }
        if (selected.tracking && !legacyWriter) {
            check(moved.trackLinks.single() == BackupTrackLink(99999, 44, 1, false))
            val detached = BackupTrackLink(99999, 44, 2, true)
            check(cleared.trackLinks.single() == detached)
            check(relinked.trackLinks.sortedBy { it.mediaId } == listOf(detached, BackupTrackLink(99999, 55, 1, false)))
        } else {
            check(moved.trackLinks.isEmpty() && cleared.trackLinks.isEmpty() && relinked.trackLinks.isEmpty())
        }
    }

    private suspend fun checkLocalHistory(ownerId: Long, chapterId: Long, expected: List<BackupReadingSession>, duration: Long) {
        val row = history.getHistoryByMangaId(ownerId).single()
        check(row.chapterId == chapterId && row.readDuration == duration)
        check(row.readAt?.time == (expected.lastOrNull()?.endedAtMillis ?: 0L))
        val sessions = history.getReadingSessions(setOf(ownerId)).map {
            check(it.chapterId == chapterId)
            BackupReadingSession(checkNotNull(it.sessionId), it.readAt.time, it.sessionReadDuration)
        }
        check(sessions.sortedBy { it.endedAtMillis } == expected)
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(ownerId).single()
        check(chapter.id == chapterId && chapter.read && chapter.bookmark)
    }

    private suspend fun pull(path: String): Backup {
        val request = Request.Builder().url("$base/$path/api/sync/content")
            .header("X-API-Token", "synthetic-sync-credential").build()
        val (snapshot) = SyncHttpPolicy.pull(http.newCall(request), Injekt.get<ProtoBuf>()) {}
        return checkNotNull(snapshot?.backup)
    }

    private fun checkSharedHistory(manga: List<BackupManga>, expected: List<BackupReadingSession>, duration: Long) {
        val row = manga.single { it.url == historyUrl }.history.single()
        check(row.url == historyChapter && row.lastRead == expected.last().endedAtMillis && row.readDuration == duration)
        check(row.readingSessions.sortedBy { it.endedAtMillis } == expected)
    }

    private suspend fun selectionMatrix(peerSessions: List<BackupReadingSession>, legacyPeer: Boolean, legacyLinks: Boolean) {
        val categories = listOf(BackupCategory("Shelf-$role", order = 1, id = 7))
        CategoriesRestorer()(categories)
        MangaRestorer(true).restore(
            BackupManga(
                source, "/matrix-$role", "Matrix", version = 1, favoriteModifiedAt = 500,
                categories = listOf(1), customTitle = "Edited-$role", customModifiedAt = 501,
                chapters = listOf(BackupChapter("/matrix-chapter", "One", read = true, version = 2)),
                history = listOf(BackupHistory("/matrix-chapter", 50000, 200)),
                tracking = listOf(BackupTracking(99999, 3, mediaId = 11, title = "Fixture")),
            ),
            categories,
        )
        for (mask in 0 until 64) {
            val selected = options.copy(
                readEntries = mask and 1 != 0,
                categories = mask and 2 != 0,
                chapters = mask and 4 != 0,
                history = mask and 8 != 0,
                tracking = mask and 16 != 0,
                customInfo = mask and 32 != 0,
            )
            // An empty slot per sender and mask avoids retaining fields from an earlier remote snapshot.
            sync.clientHost().set("$base/matrix/$role/$mask")
            sync.setSyncSettings(selected)
            exchange()
            barrier("matrix-$mask")
            val data = pull("matrix/$peer/$mask")
            checkPublishedLinks(data, selected, legacyLinks)
            if (!selected.categories) {
                check(data.backupCategories.isEmpty() && data.categoryRemovals.isEmpty())
            } else if (mixed) {
                checkSharedKeys(data, allowLegacy = first)
            } else {
                checkSharedKeys(data)
                check(data.categoryRemovals.single() == BackupCategoryRemoval(deletedKey, 2))
                check(data.backupCategories.none { it.syncKey == deletedKey })
                val after = data.backupCategories.single { it.syncKey == renamedKey }
                check(after.name == "After" && after.revision == 2L)
                val linked = data.backupManga.single { it.url == "/shelves" }
                check(linked.categories == listOf(after.order))
                check(linked.categoryLinks.single() == BackupCategoryLink(after.order, 1, false))
            }
            // The older B has no new assertions. Its own fresh uploads still prove what it persisted.
            if (selected.history) {
                checkSharedHistory(data.backupManga, peerSessions, 1_200)
            } else {
                check(data.backupManga.single { it.url == historyUrl }.history.isEmpty())
            }
            val releases = data.backupManga.single { it.url == bookmarkUrl }.chapters
            if (selected.chapters) {
                checkPublishedBookmarks(releases, legacyPeer)
            } else {
                check(releases.isEmpty())
            }
            val row = data.backupManga.single { it.url == "/matrix-$peer" }
            check(data.backupManga.none { it.url == "/matrix-$role" })
            check(data.backupManga.any { it.url == "/outside" } == selected.readEntries)
            check(row.chapters.isNotEmpty() == selected.chapters)
            check(row.history.isNotEmpty() == selected.history)
            check(row.tracking.isNotEmpty() == selected.tracking)
            check(row.categories.isNotEmpty() == selected.categories)
            check(data.backupCategories.any { it.name == "Shelf-$peer" } == selected.categories)
            check(row.customTitle == if (selected.customInfo) "Edited-$peer" else null)
            check(row.customModifiedAt == if (selected.customInfo) 501L else 0L)
        }
        barrier("finished")
    }
}
// KMK <--
