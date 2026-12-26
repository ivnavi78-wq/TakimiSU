package eu.kanade.tachiyomi.ui.manga

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PortableSnapshotPolicyTest {
    @Test
    fun `legacy portable v2 and current version are accepted`() {
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(schemaVersion = 2))
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot())
    }

    @Test
    fun `partial native snapshot retains an explicit nonnegative warning count`() {
        val snapshot = TakimiPortableTachibkSnapshot(unconfirmedFrozenCount = 15)
        PortableSnapshotPolicy.validate(snapshot)
        val restored = Json.decodeFromString(TakimiPortableTachibkSnapshot.serializer(), Json.encodeToString(TakimiPortableTachibkSnapshot.serializer(), snapshot))
        assertEquals(15, restored.unconfirmedFrozenCount)
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validate(snapshot.copy(unconfirmedFrozenCount = -1))
        }
    }

    @Test
    fun `future schema and foreign application are rejected`() {
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(schemaVersion = 999))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(app = "Other"))
        }
    }

    @Test
    fun `conflicting metadata for same identity is rejected`() {
        val first = PortableMangaMeta(sourceId = 1L, url = "/title", note = "one")
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(mangaMeta = listOf(first, first)))
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validate(
                TakimiPortableTachibkSnapshot(mangaMeta = listOf(first, first.copy(note = "two"))),
            )
        }
    }

    @Test
    fun `duplicate and self referencing bridge identities are rejected`() {
        val link = PortableBridgeLink(
            primarySourceId = 1L,
            primaryUrl = "/primary",
            bridgeSourceId = 2L,
            bridgeSourceName = "fixture",
            bridgeUrl = "/donor",
            maxBridgedChapter = 0.0,
        )
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(bridges = listOf(link)))
        for (links in listOf(
            listOf(link, link.copy(bridgeUrl = "/other")),
            listOf(link, link.copy(primaryUrl = "/other")),
            listOf(link.copy(bridgeSourceId = 1L, bridgeUrl = "/primary")),
        )) {
            assertThrows(IllegalArgumentException::class.java) {
                PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(bridges = links))
            }
        }
    }

    @Test
    fun `explicit malformed schema never falls back to v1`() {
        fun root(raw: String) = Json.parseToJsonElement(raw) as JsonObject
        assertEquals(1, PortableSnapshotPolicy.schemaVersion(root("{}")))
        assertEquals(3, PortableSnapshotPolicy.schemaVersion(root("{}"), 3))
        assertEquals(2, PortableSnapshotPolicy.schemaVersion(root("{\"schemaVersion\":2}")))
        for (raw in listOf("null", "{}", "[]", "\"unknown\"", "0", "999", "2.5")) {
            assertThrows(IllegalArgumentException::class.java) {
                PortableSnapshotPolicy.schemaVersion(root("{\"schemaVersion\":$raw}"))
            }
        }
        PortableSnapshotPolicy.validateApp(root("{}"))
        PortableSnapshotPolicy.validateApp(root("{\"app\":\"TakimiSU\"}"))
        for (raw in listOf("null", "{}", "42", "\"Other\"")) {
            assertThrows(IllegalArgumentException::class.java) {
                PortableSnapshotPolicy.validateApp(root("{\"app\":$raw}"))
            }
        }
    }

    @Test
    fun `mixed preference types and non finite values are rejected`() {
        PortableSnapshotPolicy.validatePrefs(TakimiPrefBundle(booleans = mapOf("a" to true), ints = mapOf("b" to 2)))
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validatePrefs(TakimiPrefBundle(booleans = mapOf("a" to true), ints = mapOf("a" to 1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validatePrefs(TakimiPrefBundle(floats = mapOf("a" to Float.NaN)))
        }
    }

    @Test
    fun `runtime setting ranges reject invalid values without changing valid boundaries`() {
        assertTrue(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_manga_timeout_sec_v1", eu.kanade.tachiyomi.data.library.LibraryFetchBudget.AUTO))
        assertTrue(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_manga_timeout_sec_v1", 0))
        assertTrue(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_manga_timeout_sec_v1", 120))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_manga_timeout_sec_v1", -1))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_per_source_concurrency_v1", 100))
        // KMK --> Adaptive and every explicit worker choice must survive portable restore.
        for (workers in 0..4) {
            assertTrue(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_per_source_concurrency_v1", workers))
        }
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_per_source_concurrency_v1", -1))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_per_source_concurrency_v1", 5))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_update_per_source_concurrency_v1", "0"))
        // KMK <--
        assertTrue(PortableSnapshotPolicy.acceptSettingValue("takimisu_reader_autoscroll_speed_v1", 0.4f))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_reader_autoscroll_speed_v1", Float.POSITIVE_INFINITY))
        assertFalse(PortableSnapshotPolicy.acceptSettingValue("takimisu_reader_night_start_hour_v1", 24))
    }

    @Test
    fun `bridge chain is rejected before restore can mutate first link`() {
        val first = PortableBridgeLink(1L, "/a", 2L, "fixture", "/b", maxBridgedChapter = 1.0)
        val second = PortableBridgeLink(2L, "/b", 3L, "fixture", "/c", maxBridgedChapter = 2.0)
        assertThrows(IllegalArgumentException::class.java) {
            PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(bridges = listOf(first, second)))
        }
    }

    @Test
    fun `only missing unambiguous shadow donors can be reconstructed`() {
        assertTrue(PortableSnapshotPolicy.canRecoverShadowDonor(false, false, "/donor", 0))
        assertTrue(PortableSnapshotPolicy.canRecoverShadowDonor(false, false, "/donor", 1))
        assertFalse(PortableSnapshotPolicy.canRecoverShadowDonor(true, false, "/donor", 0))
        assertFalse(PortableSnapshotPolicy.canRecoverShadowDonor(false, true, "/donor", 1))
        assertFalse(PortableSnapshotPolicy.canRecoverShadowDonor(false, false, "", 0))
        assertFalse(PortableSnapshotPolicy.canRecoverShadowDonor(false, false, "/donor", 2))
    }

    @Test
    fun `legacy frozen identity requires corroboration and never overrides known fields`() {
        assertTrue(PortableSnapshotPolicy.acceptFrozenIdentity(null, null, 7, "/title", true, true))
        assertTrue(PortableSnapshotPolicy.acceptFrozenIdentity(7, null, 7, "/title", true, true))
        assertFalse(PortableSnapshotPolicy.acceptFrozenIdentity(null, null, 7, "/title", false, true))
        assertFalse(PortableSnapshotPolicy.acceptFrozenIdentity(null, null, 7, "/title", true, false))
        assertFalse(PortableSnapshotPolicy.acceptFrozenIdentity(8, null, 7, "/title", true, true))
        assertFalse(PortableSnapshotPolicy.acceptFrozenIdentity(null, "/other", 7, "/title", true, true))
        assertFalse(PortableSnapshotPolicy.acceptFrozenIdentity(null, null, 7, "", true, true))
    }

    @Test
    fun `incomplete export reports counts only`() {
        PortableSnapshotPolicy.requireCompleteExport(0)
        val error = assertThrows(PortableSnapshotPolicy.IncompleteExport::class.java) {
            PortableSnapshotPolicy.requireCompleteExport(3)
        }
        assertEquals(3, error.missingReferences)
        val detailed = assertThrows(PortableSnapshotPolicy.IncompleteExport::class.java) {
            PortableSnapshotPolicy.requireCompleteExport(mapOf("manga_missing" to 2, "page_bookmarks" to 4, "category_rules" to 0))
        }
        assertEquals(6, detailed.missingReferences)
        assertEquals(mapOf("manga_missing" to 2, "page_bookmarks" to 4), detailed.reasons)
        assertEquals("Portable backup contains unresolved references", error.message)
    }
}
