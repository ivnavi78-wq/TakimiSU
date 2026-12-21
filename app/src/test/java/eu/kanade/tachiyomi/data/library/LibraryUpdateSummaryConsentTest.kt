package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.BuildConfig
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

        // KMK --> Match SharedPreferences.all, which contains only explicitly set values.
        override fun getAll(): Map<String, String> = strings.filterValues { it.isSet() }.mapValues { it.value.get() }
        // KMK <--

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
    fun `current build sample window is bounded and old consent cannot recreate erased samples`() {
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

    // KMK -->
    private val legacy = Preference.appStateKey("takimisu_update_history_v1")
    private val timing = Preference.appStateKey("takimisu_timing_v1_")
    private val timingHistory = Preference.appStateKey("takimisu_timing_history_v1_")

    @Test
    fun `upgrade keeps the last report even from an older build and removes all comparison data`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val consent = requireNotNull(LibraryUpdateSummary.begin(store))
        val last = report.copy(versionCode = BuildConfig.VERSION_CODE - 1)
        LibraryUpdateSummary.save(store, consent, last)
        val raw = LibraryUpdateSummary.preference(store).get()
        val stale = listOf(
            legacy,
            timingHistory + "statistics",
            timingHistory + "retired",
            timing + "retired",
            timing + "library_update_manual",
            timing + "library_update_auto",
            timing + "library_filter_search",
        )
        stale.forEach { store.getString(it, "").set("""{"versionCode":${BuildConfig.VERSION_CODE}}""") }
        val current = TakimiTimings.Metric.STATISTICS
        val old = TakimiTimings.Metric.LIBRARY_FILTER
        val sample = TakimiTimings.Sample(44, "returned", true)
        TakimiTimings.record(store, consent, current, sample)
        TakimiTimings.record(store, consent, old, sample, BuildConfig.VERSION_CODE - 1)
        TakimiManualDiagnostics.update(store, consent) { it.copy(versionCode = BuildConfig.VERSION_CODE - 1) }
        val unrelated = store.getString(Preference.appStateKey("unrelated"), "")
        unrelated.set("preserved")
        repeat(2) {
            assertEquals(true, LibraryUpdateSummary.pruneObsolete(store))
            assertEquals(consent, LibraryUpdateSummary.begin(store))
            assertEquals(raw, LibraryUpdateSummary.preference(store).get())
            assertEquals("preserved", unrelated.get())
            val snapshot = requireNotNull(TakimiTimings.exportSnapshot(store, consent))
            assertEquals(last, snapshot.lastUpdate)
            assertEquals(setOf(current), snapshot.current.keys)
            assertEquals(listOf(sample), snapshot.current.getValue(current).samples)
            assertEquals(emptySet<String>(), store.getAll().keys.intersect(stale + TakimiManualDiagnostics.key + (timing + "library_filter")))
        }
        TakimiManualDiagnostics.update(store, consent) { it.copy(observations = mapOf("READER" to "pass")) }
        LibraryUpdateSummary.pruneObsolete(store)
        assertEquals("pass", TakimiManualDiagnostics.read(store, consent).observations["READER"])
    }

    @Test
    fun `manual scheduled targeted cancelled and changed build updates each replace the sole retained result`() {
        LibraryUpdateSummary.setEnabled(store, true)
        val consent = requireNotNull(LibraryUpdateSummary.begin(store))
        val manual = report.copy(versionCode = 199, selectionScope = "all_library", automatic = false, attempted = 1)
        val runs = listOf(
            manual,
            manual.copy(elapsedMillis = 888),
            manual.copy(automatic = true),
            manual.copy(selectionScope = "selected_titles"),
            manual.copy(status = "cancelled", successful = 0),
            manual.copy(versionCode = 200),
        )
        for ((index, run) in runs.withIndex()) {
            val old = LibraryUpdateSummary.preference(store).get()
            LibraryUpdateSummary.save(store, consent, run, listOf(index.toLong()))
            val raw = LibraryUpdateSummary.preference(store).get()
            assertEquals(run, TakimiTimings.exportSnapshot(store, consent)?.lastUpdate)
            assertEquals(emptyList<Long>(), LibraryUpdateSummary.localSourceIds(consent, old))
            assertEquals(listOf(index.toLong()), LibraryUpdateSummary.localSourceIds(consent, raw))
            assertEquals(setOf(LibraryUpdateSummary.consentPreference(store).key(), LibraryUpdateSummary.preference(store).key()), store.getAll().keys)
        }
        val metric = TakimiTimings.Metric.STATISTICS
        for (version in BuildConfig.VERSION_CODE - 3..BuildConfig.VERSION_CODE) {
            TakimiTimings.record(store, consent, metric, TakimiTimings.Sample(100, "returned", true), version)
        }
        assertEquals(1L, TakimiTimings.snapshot(store, consent)[metric]?.count)
        assertEquals(4L, TakimiTimings.storageCost(store, consent).writes)
        assertEquals(false, store.getAll().keys.any { it.startsWith(timingHistory) })
        LibraryUpdateSummary.clear(store)
        val next = requireNotNull(LibraryUpdateSummary.begin(store))
        LibraryUpdateSummary.save(store, consent, manual)
        assertNull(TakimiTimings.exportSnapshot(store, consent))
        assertNull(TakimiTimings.exportSnapshot(store, next)?.lastUpdate)
        assertEquals(0L, TakimiTimings.storageCost(store, next).writes)
    }

    @Test
    fun `disabled startup and revocation scrub unknown and malformed archived keys`() {
        for (enable in listOf(false, true)) {
            if (enable) LibraryUpdateSummary.setEnabled(store, true)
            val keys = listOf(legacy, timing + "retired", timingHistory + "retired", TakimiManualDiagnostics.key, LibraryUpdateSummary.preference(store).key())
            keys.forEach { store.getString(it, "").set("invalid") }
            if (enable) LibraryUpdateSummary.setEnabled(store, false) else LibraryUpdateSummary.pruneObsolete(store)
            assertEquals(emptySet<String>(), store.getAll().keys)
            assertNull(LibraryUpdateSummary.begin(store))
        }
    }
    // KMK <--
}
