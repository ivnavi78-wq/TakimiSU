package eu.kanade.tachiyomi.data.library

import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class LibraryUpdateSummaryConsentTest {
    private val values = mutableMapOf<String, String>()
    private val store = mockk<PreferenceStore>().also { store ->
        every { store.getString(any(), any()) } answers {
            val key = firstArg<String>()
            val defaultValue = secondArg<String>()
            mockk<Preference<String>>().also { preference ->
                every { preference.get() } answers { values[key] ?: defaultValue }
                every { preference.set(any()) } answers { values[key] = firstArg<String>() }
                every { preference.delete() } answers {
                    values.remove(key)
                    Unit
                }
            }
        }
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

}
