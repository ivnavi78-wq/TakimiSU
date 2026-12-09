package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class PortableSnapshotPolicyTest {
    @Test
    fun `legacy portable v2 and current version are accepted`() {
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot(schemaVersion = 2))
        PortableSnapshotPolicy.validate(TakimiPortableTachibkSnapshot())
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
}
