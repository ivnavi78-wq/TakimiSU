package eu.kanade.tachiyomi.r7a

import android.system.Os
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.download.DownloadRenameJournal
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import eu.kanade.tachiyomi.ui.manga.ScanlatorPinEntry
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import mihon.domain.migration.usecases.TakimiMigrationJournal
import org.junit.Test
import java.io.File

// KMK -->
/** Three successive instrumentation processes. No private data or network fixtures. */
class JsonStoreRecoveryTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val rename = DownloadRenameJournal(context)
    private val parallelIds = 301L..304L

    private class Store(val name: String, val put: (Long) -> Boolean, val contains: (Long) -> Boolean)

    private val stores = listOf(
        Store("category_rules", { TakimiCategoryRuleEngine.importManualLockedIds(setOf(it)) }) {
            it in TakimiCategoryRuleEngine.exportManualLockedIdsStrict()
        },
        Store("library_audit", { TakimiLibraryAudit.importExemptIdsChecked(setOf(it)) }) {
            it in TakimiLibraryAudit.exportExemptIdsStrict()
        },
        Store("marathon_queue", { TakimiMarathonStore.importQueueChecked(listOf(it)) }) {
            it in TakimiMarathonStore.exportQueueStrict()
        },
        Store("chapter_bridge", { TakimiChapterBridgeStore.registerBridge(it, it + 10000L, 12, "fixture", "/donor/$it", 1.0) }) {
            TakimiChapterBridgeStore.getLinkForPrimary(it) != null
        },
        Store("page_bookmarks", { TakimiPageBookmarkStore.addOrUpdateChecked(it, it, 1.0, "chapter", 0, "test") }) {
            TakimiPageBookmarkStore.isPageBookmarked(it, it, 0)
        },
        Store("scanlator_pins", { TakimiScanlatorPinStore.importPinsChecked(listOf(ScanlatorPinEntry(it, "Team", true))) }) {
            TakimiScanlatorPinStore.getPin(it) != null
        },
        Store("banner_hashes", { TakimiBannerFilterStore.importHashesChecked(listOf(it)) }) { id ->
            TakimiBannerFilterStore.exportEntriesStrict().any { it.hash == id }
        },
        Store("smart_ahead_state", {
            SmartAheadDownloadPlanner.recordMangaOpened(it)
            it in SmartAheadDownloadPlanner.getActiveMangaIds()
        }) { it in SmartAheadDownloadPlanner.getActiveMangaIds() },
        Store("download_rename_journal", { id ->
            val entry = DownloadRenameJournal.Entry(
                1L, 12L, "/series", "Fixture", id, "/chapter/$id", "before", null, "after", null,
                "content://fixture/folder", "content://fixture/$id", "$id.cbz", false,
            )
            rename.record(listOf(entry))
        }) { id -> checkNotNull(rename.forManga(1L)).any { it.chapterId == id } },
    )
    private val caches = mapOf<String, () -> Unit>(
        "radar_cache" to { SourceRadar.clearCache() },
        "radar_source_health" to { RadarSourceHealth.clearAll() },
        "release_predictor_cache" to { TakimiReleasePredictor.invalidateCache() },
    )

    private fun initialize() {
        TakimiMigrationJournal.init(context)
        TakimiChapterBridgeStore.init(context)
        TakimiCategoryRuleEngine.init(context)
        TakimiLibraryAudit.init(context)
        TakimiMarathonStore.init(context)
        TakimiPageBookmarkStore.init(context)
        TakimiScanlatorPinStore.init(context)
        TakimiBannerFilterStore.init(context)
        SmartAheadDownloadPlanner.init(context)
        RadarSourceHealth.init(context)
        TakimiReleasePredictor.init(context)
        SourceRadar.initCacheDir(context)
        SourceRadar.getCacheStats()
    }

    private fun file(name: String) = File(context.filesDir, "takimisu_$name.json")
    private fun allFiles() = (stores.map { it.name } + caches.keys).map(::file)
    private fun verifyFiles() {
        allFiles().forEach { file ->
            check(file.isFile && !File(file.path + ".bak").exists() && !File(file.path + ".new").exists()) { file.name }
            Json.parseToJsonElement(file.readText())
        }
    }

    @Test
    fun seedJsonStores() {
        initialize()
        stores.forEach { check(it.put(101L) && it.contains(101L)) { it.name } }
        caches.values.forEach { it() }
        RadarSourceHealth.recordFailure(101L, "fixture", httpCode = 429)
        check(101L in RadarSourceHealth.entries.value)
        verifyFiles()
        allFiles().forEach { file ->
            check(file.renameTo(File(file.path + ".bak")))
            file.writeText("{")
            File(file.path + ".new").writeText("[")
        }
    }

    private fun refuseWrite(base: File, readOnly: Boolean, action: () -> Unit) {
        val pending = File(base.path + ".new")
        if (readOnly) {
            pending.writeText("uncommitted")
            Os.chmod(pending.path, 256) // 0400
            check(!pending.canWrite())
        } else {
            check(pending.mkdir())
            File(pending, "block").writeText("fixture")
        }
        try {
            action()
        } finally {
            if (pending.exists()) check(pending.deleteRecursively())
        }
    }

    @Test
    fun recoverJsonStores() = runBlocking<Unit> {
        initialize()
        check(101L in RadarSourceHealth.entries.value)
        stores.forEach { check(it.contains(101L)) { it.name } }
        verifyFiles()
        for (store in stores) {
            val base = file(store.name)
            val original = base.readBytes()
            val legacy = File(base.path + ".bak")
            legacy.writeBytes(original)
            check(!store.put(201L)) { store.name }
            check(original.contentEquals(legacy.readBytes()) && legacy.delete())
            check(original.contentEquals(base.readBytes()))
            initialize()
            check(store.contains(101L) && !store.contains(201L)) { store.name }
            for (readOnly in listOf(false, true)) {
                val deniedId = if (readOnly) 203L else 202L
                refuseWrite(base, readOnly) { check(!store.put(deniedId)) { store.name } }
                check(original.contentEquals(base.readBytes()))
                initialize()
                check(store.contains(101L) && !store.contains(deniedId)) { store.name }
            }
            parallelIds.map { id -> async(Dispatchers.IO) { check(store.put(id)) { store.name } } }.awaitAll()
            check(parallelIds.all(store.contains)) { store.name }
        }
        for ((name, clear) in caches) {
            val base = file(name)
            for (readOnly in listOf(false, true)) {
                if (name == "radar_source_health") RadarSourceHealth.recordFailure(101L, "fixture", httpCode = 429)
                refuseWrite(base, readOnly, clear)
                check(!base.exists()) { name }
                clear()
                check(base.isFile) { name }
            }
            parallelIds.map { async(Dispatchers.IO) { clear() } }.awaitAll()
        }
        verifyFiles()
        allFiles().forEach { File(it.path + ".new").writeText("[") }
    }

    @Test
    fun verifyJsonStores() {
        initialize()
        for (store in stores) {
            check(store.contains(101L) && parallelIds.all(store.contains)) { store.name }
            check((201L..203L).none(store.contains)) { store.name }
        }
        check(RadarSourceHealth.entries.value.isEmpty())
        check(SourceRadar.getCacheStats().first == 0)
        verifyFiles()
    }
}
// KMK <--
