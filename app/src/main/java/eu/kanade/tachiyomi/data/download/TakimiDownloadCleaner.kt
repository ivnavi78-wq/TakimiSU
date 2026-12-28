package eu.kanade.tachiyomi.data.download

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.LogPrivacy
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetHistory
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicBoolean

object TakimiDownloadCleaner {
    const val CLEANUP_DAYS_PREF_KEY = "takimisu_download_cleanup_days_v1"
    const val KEEP_LAST_PREF_KEY = "takimisu_download_cleanup_keep_last_v1"
    private const val LAST_AUTO_RUN_PREF_KEY = "takimisu_download_cleanup_last_run_v1"

    private const val DAY_MILLIS = 86_400_000L
    private const val AUTO_RUN_INTERVAL_MILLIS = 12L * 60L * 60L * 1000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isCleaning = AtomicBoolean(false)
    private val cleanupMutex = Mutex()

    data class CleanupResult(
        val deletedChapters: Int,
        val affectedMangas: Int,
    )

    // KMK --> A manual request uses precisely the values shown in its confirmation.
    internal data class ManualCleanup(val days: Int, val keepLast: Int)

    internal fun manualCleanup(store: PreferenceStore): ManualCleanup = ManualCleanup(
        days = store.getInt(CLEANUP_DAYS_PREF_KEY, 0).get().takeIf { it > 0 } ?: 7,
        keepLast = store.getInt(KEEP_LAST_PREF_KEY, 2).get().coerceIn(0, 20),
    )
    // KMK <--

    fun triggerAutoCleanupIfNeeded() {
        val prefStore = Injekt.get<PreferenceStore>()
        val days = prefStore.getInt(CLEANUP_DAYS_PREF_KEY, 0).get()
        if (days <= 0) return
        val now = System.currentTimeMillis()
        val lastRun = prefStore.getLong(LAST_AUTO_RUN_PREF_KEY, 0L).get()
        if (now - lastRun in 0 until AUTO_RUN_INTERVAL_MILLIS) return
        if (!isCleaning.compareAndSet(false, true)) return
        scope.launch {
            try {
                // KMK -->
                cleanOldReadDownloads()
                // KMK <--
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // KMK -->
                android.util.Log.e("TakimiDownloadCleaner", "Auto cleanup failed [${LogPrivacy.failure(e)}]")
                // KMK <--
            } finally {
                isCleaning.set(false)
            }
        }
    }

    // KMK -->
    internal suspend fun cleanOldReadDownloads(confirmed: ManualCleanup? = null): CleanupResult = cleanupMutex.withLock {
        cleanLocked(confirmed)
    }

    private suspend fun cleanLocked(confirmed: ManualCleanup?): CleanupResult = withContext(Dispatchers.IO) {
        val prefStore = Injekt.get<PreferenceStore>()
        val maxDays = confirmed?.days ?: prefStore.getInt(CLEANUP_DAYS_PREF_KEY, 0).get()
        if (maxDays <= 0) return@withContext CleanupResult(0, 0)
        val keepLast = confirmed?.keepLast ?: prefStore.getInt(KEEP_LAST_PREF_KEY, 2).get().coerceIn(0, 20)
        // KMK <--

        val downloadManager = Injekt.get<DownloadManager>()
        val downloadPreferences = Injekt.get<DownloadPreferences>()
        val sourceManager = Injekt.get<SourceManager>()
        val getLibraryManga = Injekt.get<GetLibraryManga>()
        val getChaptersByMangaId = Injekt.get<GetChaptersByMangaId>()
        val getHistory = Injekt.get<GetHistory>()

        val removeBookmarked = downloadPreferences.removeBookmarkedChapters().get()
        val excludedCategories = downloadPreferences.removeExcludeCategories().get()
            .mapNotNull { it.toLongOrNull() }
            .toSet()

        val cutoffMillis = System.currentTimeMillis() - maxDays.toLong() * DAY_MILLIS
        val libraryMangas = getLibraryManga.await().distinctBy { it.id }

        var totalDeleted = 0
        var affectedMangas = 0

        for (libManga in libraryMangas) {
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            // KMK -->
            if (confirmed == null && prefStore.getInt(CLEANUP_DAYS_PREF_KEY, 0).get() != maxDays) break
            // KMK <--
            val manga = libManga.manga
            if (manga.isLocal()) continue
            val isExcluded = excludedCategories.isNotEmpty() && (
                libManga.categories.any { it in excludedCategories } ||
                    (0L in excludedCategories && libManga.categories.isEmpty())
                )
            if (isExcluded) continue
            if (downloadManager.getDownloadCount(manga) <= 0) continue

            val source = sourceManager.get(manga.source) ?: continue
            val chapters = getChaptersByMangaId.await(manga.id, applyFilter = false)
            if (chapters.isEmpty()) continue

            val historyMap = getHistory.await(manga.id)
                .associate { it.chapterId to (it.readAt?.time ?: 0L) }

            val readDownloaded = chapters
                .filter { ch ->
                    ch.read &&
                        (!ch.bookmark || removeBookmarked) &&
                        downloadManager.isChapterDownloaded(
                            chapterName = ch.name,
                            chapterScanlator = ch.scanlator,
                            chapterUrl = ch.url,
                            mangaTitle = manga.ogTitle,
                            sourceId = manga.source,
                        )
                }
                .sortedWith(
                    compareByDescending<tachiyomi.domain.chapter.model.Chapter> { ch ->
                        historyMap[ch.id] ?: 0L
                    }.thenByDescending { it.chapterNumber },
                )

            if (readDownloaded.size <= keepLast) continue

            val toDelete = readDownloaded.drop(keepLast).filter { ch ->
                // Upload/fetch dates do not establish when a user read a chapter.
                val refTime = historyMap[ch.id] ?: 0L
                refTime in 1L..cutoffMillis
            }

            if (toDelete.isNotEmpty()) {
                val deleted = downloadManager.deleteOldReadChapters(toDelete, manga, source, readBeforeMillis = cutoffMillis)
                totalDeleted += deleted.size
                if (deleted.isNotEmpty()) affectedMangas++
            }
        }

        prefStore.getLong(LAST_AUTO_RUN_PREF_KEY, 0L).set(System.currentTimeMillis())
        CleanupResult(deletedChapters = totalDeleted, affectedMangas = affectedMangas)
    }
}
