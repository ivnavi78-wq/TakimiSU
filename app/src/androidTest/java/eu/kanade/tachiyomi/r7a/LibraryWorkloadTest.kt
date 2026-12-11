package eu.kanade.tachiyomi.r7a

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.GZIPOutputStream

// KMK -->
/** Real restore, selection, WorkManager, catalogue calls and chapter reconciliation on a disposable emulator. */
class LibraryWorkloadTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = Injekt.get<PreferenceStore>()
    private val sizes = listOf(40, 20, 12, 8)
    private val sources = sizes.indices.map { DelayedSource(it) }

    private class DelayedSource(val index: Int) : HttpSource() {
        override val name = "Queue fixture $index"
        override val lang = "en"
        override val baseUrl = "https://fixture.invalid"
        override val supportsLatest = false
        val seen = ConcurrentHashMap.newKeySet<String>()

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            check(!fetchDetails && fetchChapters && chapters.size == 1)
            check(seen.add(manga.url))
            val number = manga.url.substringAfterLast('/').toInt()
            val latency = when (index) {
                0 -> listOf(250L, 1750L, 450L, 2050L, 1100L)[number % 5]
                1 -> 1700L
                else -> 350L
            }
            delay(latency)
            return SMangaUpdate(manga, chapters)
        }
    }

    @Test
    fun libraryWorkload() = runBlocking {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val manager = Injekt.get<SourceManager>()
        withTimeout(30_000) { manager.isInitialized.first { it } }
        // Register only in this test process. Application startup has already loaded bundled sources.
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val original = registry.value
        check(Injekt.get<GetLibraryManga>().await().isEmpty())
        try {
            registry.value = original + sources.associateBy { it.id }
            val ids = restoreLibrary()
            LibraryUpdateSummary.setEnabled(store, true)
            Injekt.get<LibraryPreferences>().autoUpdateMetadata().set(false)
            for (mode in listOf(2, 0)) {
                sources.forEach { it.seen.clear() }
                store.getInt(TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY, 0).set(mode)
                assertTrue(LibraryUpdateJob.startNow(context, mangaIds = ids))
                waitForWork("LibraryUpdate-manual")
                val summary = checkNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
                val result = checkNotNull(liveLibraryUpdate.lastResult()).snapshot
                assertEquals(1805, summary.librarySize)
                assertEquals(ids.size, summary.queued)
                assertEquals(ids.size, summary.successful)
                assertEquals(ids.size, result.processed)
                assertEquals(0, summary.unfinished)
                assertEquals(sizes, sources.map { it.seen.size })
                android.util.Log.i("R3-queue", "mode=$mode " + LibraryUpdateSummary.preference(store).get())
            }
        } finally {
            LibraryUpdateSummary.setEnabled(store, false)
            registry.value = original
        }
    }

    private suspend fun restoreLibrary(): List<Long> {
        val file = File(context.cacheDir, "queue.tachibk")
        val rows = List(1805) { index ->
            val source = sources[index % sources.size]
            val url = "/fixture/${index / sources.size}"
            val chapter = BackupChapter("$url/1", "Chapter 1", chapterNumber = 1F, read = true, bookmark = true)
            BackupManga(source.id, url, "Queue $index", chapters = listOf(chapter), initialized = true)
        }
        GZIPOutputStream(file.outputStream()).use { it.write(Injekt.get<ProtoBuf>().encodeToByteArray(Backup.serializer(), Backup(rows))) }
        assertTrue(BackupRestoreJob.start(context, file.getUriCompat(context), RestoreOptions(true, false, false, false, false, false)))
        waitForWork("BackupRestore")
        file.delete()
        val start = SystemClock.elapsedRealtime()
        val library = Injekt.get<GetLibraryManga>().await().distinctBy { it.manga.id }
        assertEquals(1805, library.size)
        android.util.Log.i("R3-queue", "library_ms=${SystemClock.elapsedRealtime() - start}")
        return sources.flatMap { source ->
            library.filter { it.manga.source == source.id }.sortedBy { it.manga.url.substringAfterLast('/').toInt() }
                .take(sizes[source.index]).map { it.manga.id }
        }.also { assertEquals(sizes.sum(), it.size) }
    }

    private suspend fun waitForWork(name: String) {
        val work = context.workManager
        val result = withTimeout(240_000) {
            var info = work.getWorkInfosForUniqueWork(name).await().single()
            while (!info.state.isFinished) {
                delay(250)
                info = checkNotNull(work.getWorkInfoById(info.id).await())
            }
            info
        }
        assertEquals(name, WorkInfo.State.SUCCEEDED, result.state)
    }
}
// KMK <--
