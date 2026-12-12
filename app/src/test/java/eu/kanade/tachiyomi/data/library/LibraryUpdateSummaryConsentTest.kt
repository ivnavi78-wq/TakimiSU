package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class LibraryUpdateSummaryConsentTest {
    private val store = object : PreferenceStore by InMemoryPreferenceStore() {
        private val strings = mutableMapOf<String, InMemoryPreferenceStore.InMemoryPreference<String>>()

        override fun getString(key: String, defaultValue: String): Preference<String> =
            strings.getOrPut(key) { InMemoryPreferenceStore.InMemoryPreference(key, null, defaultValue) }
    }

    @AfterEach
    fun clearDiagnostics() {
        LibraryUpdateSummary.setEnabled(store, false)
    }

    private val report = LibraryUpdateSummary(1000, 1, 1, 0, 0, 0, 0, 0, "completed")

    @Test
    fun `default off removes legacy reports and does not save new ones`() {
        LibraryUpdateSummary.preference(store).set("legacy")
        assertNull(LibraryUpdateSummary.begin(store))
        assertEquals("", LibraryUpdateSummary.preference(store).get())
        LibraryUpdateSummary.save(store, "", report)
        assertEquals("", LibraryUpdateSummary.preference(store).get())
    }

    @Test
    fun `clear or disable invalidates previous consent even after enabling again`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val first = requireNotNull(LibraryUpdateSummary.begin(store))
        LibraryUpdateSummary.save(store, first, report)
        assertNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))

        LibraryUpdateSummary.clear(store)
        val second = requireNotNull(LibraryUpdateSummary.begin(store))
        assertNotEquals(first, second)
        LibraryUpdateSummary.save(store, first, report)
        assertEquals("", LibraryUpdateSummary.preference(store).get())

        LibraryUpdateSummary.setEnabled(store, false)
        LibraryUpdateSummary.setEnabled(store, true)
        LibraryUpdateSummary.save(store, second, report)
        assertEquals("", LibraryUpdateSummary.preference(store).get())
        LibraryUpdateSummary.save(store, requireNotNull(LibraryUpdateSummary.begin(store)), report)
        assertNotNull(LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()))
    }

    @Test
    fun `source names can only be resolved for the current consent and exact report in memory`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val token = requireNotNull(LibraryUpdateSummary.begin(store))
        val ids = listOf(987654321L)
        LibraryUpdateSummary.save(store, token, report, ids)
        val raw = LibraryUpdateSummary.preference(store).get()
        assertEquals(false, raw.contains(ids.single().toString()))
        assertEquals(ids, LibraryUpdateSummary.localSourceIds(token, raw))
        assertEquals(emptyList<Long>(), LibraryUpdateSummary.localSourceIds(token, "other report"))
        assertEquals(emptyList<Long>(), LibraryUpdateSummary.localSourceIds("other token", raw))
        LibraryUpdateSummary.clear(store)
        assertEquals(emptyList<Long>(), LibraryUpdateSummary.localSourceIds(token, raw))
    }

    @Test
    fun `automatic history is bounded and old consent cannot recreate erased samples`() {
        val metric = TakimiTimings.Metric.STATISTICS
        LibraryUpdateSummary.setEnabled(store, true)
        val first = requireNotNull(LibraryUpdateSummary.begin(store))
        repeat(30) { index ->
            TakimiTimings.record(store, first, metric, TakimiTimings.Sample(index.toLong(), "returned", true))
        }
        val bucket = requireNotNull(TakimiTimings.snapshot(store, first)[metric])
        assertEquals(30L, bucket.count)
        assertEquals(24, bucket.samples.size)
        assertEquals(6L, bucket.samples.first().elapsedMs)
        assertEquals(29L, bucket.samples.last().elapsedMs)

        LibraryUpdateSummary.clear(store)
        val second = requireNotNull(LibraryUpdateSummary.begin(store))
        TakimiTimings.record(store, first, metric, TakimiTimings.Sample(50L, "returned", false))
        assertEquals(emptyMap<TakimiTimings.Metric, TakimiTimings.Bucket>(), TakimiTimings.snapshot(store, second))

        TakimiTimings.record(store, second, metric, TakimiTimings.Sample(60L, "cancelled", false))
        assertEquals(1L, TakimiTimings.snapshot(store, second)[metric]?.count)
        LibraryUpdateSummary.setEnabled(store, false)
        LibraryUpdateSummary.setEnabled(store, true)
        val third = requireNotNull(LibraryUpdateSummary.begin(store))
        TakimiTimings.record(store, second, metric, TakimiTimings.Sample(70L, "returned", true))
        assertEquals(emptyMap<TakimiTimings.Metric, TakimiTimings.Bucket>(), TakimiTimings.snapshot(store, third))
    }

    @Test
    fun `queued samples flush in order and cannot restore revoked consent`() = runBlocking {
        LibraryUpdateSummary.setEnabled(store, true)
        val consent = requireNotNull(LibraryUpdateSummary.begin(store))
        val metric = TakimiTimings.Metric.STATISTICS
        repeat(10) { index ->
            TakimiTimings.enqueue(store, consent, metric, TakimiTimings.Sample(index.toLong(), "returned", true))
        }
        TakimiTimings.flushPending()
        val bucket = requireNotNull(TakimiTimings.snapshot(store, consent)[metric])
        assertEquals(10L, bucket.count)
        assertEquals((0L..9L).toList(), bucket.samples.map { it.elapsedMs })
        TakimiTimings.enqueue(store, consent, metric, TakimiTimings.Sample(100L, "returned", true))
        LibraryUpdateSummary.clear(store)
        val next = requireNotNull(LibraryUpdateSummary.begin(store))
        TakimiTimings.flushPending()
        assertEquals(emptyMap<TakimiTimings.Metric, TakimiTimings.Bucket>(), TakimiTimings.snapshot(store, next))
    }

    @Test
    fun `manual checks and probes survive reload but not clear or version change`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val consent = requireNotNull(LibraryUpdateSummary.begin(store))
        val library = TakimiManualDiagnostics.LibraryProbe(781, 10, 100)
        val memory = TakimiManualDiagnostics.MemoryProbe(100, 200, 300)
        TakimiManualDiagnostics.update(store, consent) { it.copy(observations = mapOf("BACKUP" to "fail"), libraryProbe = library) }
        TakimiManualDiagnostics.update(store, consent) { it.copy(memoryProbe = memory) }
        val restored = TakimiManualDiagnostics.read(store, consent)
        assertEquals(mapOf("BACKUP" to "fail"), restored.observations)
        assertEquals(library, restored.libraryProbe)
        assertEquals(memory, restored.memoryProbe)
        assertEquals(emptyMap<String, String>(), TakimiManualDiagnostics.read(store, consent, restored.versionCode + 1).observations)

        LibraryUpdateSummary.clear(store)
        val next = requireNotNull(LibraryUpdateSummary.begin(store))
        assertNull(TakimiManualDiagnostics.update(store, consent) { restored })
        assertEquals(TakimiManualDiagnostics(), TakimiManualDiagnostics.read(store, next))
        TakimiManualDiagnostics.update(store, next) { restored }
        LibraryUpdateSummary.setEnabled(store, false)
        LibraryUpdateSummary.setEnabled(store, true)
        assertEquals(TakimiManualDiagnostics(), TakimiManualDiagnostics.read(store, requireNotNull(LibraryUpdateSummary.begin(store))))
    }

    @Test
    fun `previous build measurements survive first new sample and are cleared with consent`() {
        val current = eu.kanade.tachiyomi.BuildConfig.VERSION_CODE
        val metric = TakimiTimings.Metric.STATISTICS
        LibraryUpdateSummary.setEnabled(store, true)
        val consent = requireNotNull(LibraryUpdateSummary.begin(store))
        for (version in current - 3..current) {
            TakimiTimings.record(store, consent, metric, TakimiTimings.Sample(100L, "returned", true), version)
            LibraryUpdateSummary.save(store, consent, report.copy(versionCode = version))
        }
        assertEquals(current, TakimiTimings.snapshot(store, consent)[metric]?.versionCode)
        assertEquals(listOf(current - 1, current - 2), TakimiTimings.history(store, consent).map { it.second.versionCode })
        assertEquals(listOf(current - 1, current - 2), LibraryUpdateSummary.history(store, consent).map { it.versionCode })
        assertEquals(4L, TakimiTimings.storageCost(store, consent).writes)
        val exported = requireNotNull(TakimiTimings.exportSnapshot(store, consent))
        assertEquals(current, exported.lastUpdate?.versionCode)
        assertEquals(current, exported.current[metric]?.versionCode)
        assertEquals(2, exported.history.size)
        assertEquals(2, exported.updateHistory.size)
        LibraryUpdateSummary.clear(store)
        val next = requireNotNull(LibraryUpdateSummary.begin(store))
        TakimiTimings.record(store, consent, metric, TakimiTimings.Sample(100L, "returned", true))
        assertEquals(emptyList<Pair<TakimiTimings.Metric, TakimiTimings.Bucket>>(), TakimiTimings.history(store, next))
        assertEquals(emptyList<LibraryUpdateSummary>(), LibraryUpdateSummary.history(store, next))
        assertEquals(0L, TakimiTimings.storageCost(store, next).writes)
        assertNull(TakimiTimings.exportSnapshot(store, consent))
        assertEquals(emptyMap<TakimiTimings.Metric, TakimiTimings.Bucket>(), TakimiTimings.exportSnapshot(store, next)?.current)
    }

    // KMK -->
    @Test
    fun `manual comparison survives retries schedule and cancellation but not consent withdrawal`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val token = requireNotNull(LibraryUpdateSummary.begin(store))
        val fixed = report.copy(
            versionCode = 199,
            selectionScope = "all_library",
            automatic = false,
            attempted = 1,
            perSourceConcurrency = 2,
            adaptiveSourceConcurrency = false,
            fetchDetails = true,
        )
        val adaptive = fixed.copy(elapsedMillis = 888, adaptiveSourceConcurrency = true, failed = 1, successful = 0)
        fun save(sample: LibraryUpdateSummary) = LibraryUpdateSummary.save(store, token, sample)
        fun export() = requireNotNull(TakimiTimings.exportSnapshot(store, token))
        save(fixed)
        save(fixed.copy(selectionScope = "selected_titles"))
        save(adaptive)
        assertEquals(listOf(fixed), export().updateHistory)
        val interrupted = fixed.copy(status = "cancelled", successful = 0)
        for (later in listOf(
            fixed.copy(automatic = true),
            fixed.copy(selectionScope = "category"),
            fixed.copy(attempted = 0, successful = 0, deferred = 1),
            fixed.copy(successful = 0),
            interrupted,
        )) {
            save(later)
            val snapshot = export()
            assertEquals(later, snapshot.lastUpdate)
            assertEquals(listOf(adaptive, fixed), requireNotNull(snapshot.lastUpdate).manualRuns(snapshot.updateHistory))
        }
        val last = fixed.copy(elapsedMillis = 770)
        save(last)
        assertEquals(listOf(adaptive), export().updateHistory)
        LibraryUpdateSummary.clear(store)
        save(fixed)
        assertNull(TakimiTimings.exportSnapshot(store, token))
        val next = requireNotNull(LibraryUpdateSummary.begin(store))
        assertEquals(emptyList<LibraryUpdateSummary>(), LibraryUpdateSummary.history(store, next))
        assertEquals("", LibraryUpdateSummary.preference(store).get())
    }

    @Test
    fun `comparison is bounded separately from older builds even when durations repeat`() {
        val manual = report.copy(versionCode = 199, selectionScope = "all_library", automatic = false, attempted = 1)
        val old = (198 downTo 196).map { manual.copy(versionCode = it) }
        val history = manual.archiveAfter(manual, old)
        assertEquals(listOf(199, 198, 197), history.map { it.versionCode })
        assertEquals(listOf(manual, manual), manual.manualRuns(history))
        val newer = manual.copy(versionCode = 200)
        val next = newer.archiveAfter(manual, history)
        assertEquals(listOf(199, 198), next.map { it.versionCode })
        assertEquals(listOf(newer), newer.manualRuns(next))
        val legacy = manual.copy(attempted = null)
        assertEquals(emptyList<LibraryUpdateSummary>(), legacy.manualRuns(old))
    }
    // KMK <--
}
