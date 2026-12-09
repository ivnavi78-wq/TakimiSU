package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class BridgeRecoveryPolicyTest {
    private val snapshot = ChapterBridgeLink(
        primaryMangaId = 1,
        bridgeMangaId = 3,
        bridgeSourceId = 7,
        bridgeSourceName = "fixture",
        bridgeUrl = "/donor",
        maxBridgedChapter = 10.0,
        updatedAtMillis = 1,
    )

    @Test
    fun `already restored bridge is not rewritten from stale journal`() {
        val live = snapshot.copy(maxBridgedChapter = 12.0, updatedAtMillis = 2)
        val links = mapOf(1L to live)
        check(BridgeRecoveryPolicy.restore(links, snapshot, 2) === links)
    }

    @Test
    fun `interrupted move retains newer reads and can be repeated safely`() {
        val moved = snapshot.copy(
            primaryMangaId = 2,
            maxBridgedChapter = 12.0,
            maxReadBridgedChapter = 12.0,
            readChapterNumbers = listOf(12.0),
            updatedAtMillis = 2,
        )
        val restored = checkNotNull(BridgeRecoveryPolicy.restore(mapOf(2L to moved), snapshot, 2))
        check(restored == mapOf(1L to moved.copy(primaryMangaId = 1)))
        check(BridgeRecoveryPolicy.restore(restored, snapshot, 2) === restored)
    }

    @Test
    fun `missing link is not resurrected merely from journal`() {
        check(BridgeRecoveryPolicy.restore(emptyMap(), snapshot, 2) == null)
        check(BridgeRecoveryPolicy.restore(emptyMap(), snapshot, 3) == null)
        check(BridgeRecoveryPolicy.restore(emptyMap(), snapshot, 2, true) == null)
        check(BridgeRecoveryPolicy.restore(emptyMap(), snapshot, 3, true) == mapOf(1L to snapshot))
    }

    @Test
    fun `conflicting donor ownership is never overwritten`() {
        check(BridgeRecoveryPolicy.restore(mapOf(1L to snapshot.copy(bridgeMangaId = 4)), snapshot, 2) == null)
        check(BridgeRecoveryPolicy.restore(mapOf(4L to snapshot.copy(primaryMangaId = 4)), snapshot, 2) == null)
        check(BridgeRecoveryPolicy.restore(mapOf(1L to snapshot, 2L to snapshot.copy(primaryMangaId = 2)), snapshot, 2) == null)
    }

    @Test
    fun `retirement requires current exact read records rather than cursor`() {
        val donor = Manga.create().copy(id = 3, source = 7, url = "/donor")
        val chapter = Chapter.create().copy(
            id = 4,
            mangaId = 3,
            url = "/chapter",
            name = "Chapter 10",
            chapterNumber = 10.0,
            read = true,
        )
        val record = BridgeReadRecord(3, 7, "/donor", 4, "/chapter", "Chapter 10", 10.0)
        val read = snapshot.copy(maxReadBridgedChapter = 10.0, readChapterNumbers = listOf(10.0), readRecords = listOf(record))
        check(BridgeRecoveryPolicy.hasVerifiedDonorReads(read, donor, listOf(chapter)))
        check(!BridgeRecoveryPolicy.hasVerifiedDonorReads(read, donor, listOf(chapter.copy(read = false))))
        check(!BridgeRecoveryPolicy.hasVerifiedDonorReads(read, donor, listOf(chapter.copy(url = "/other"))))
        check(!BridgeRecoveryPolicy.hasVerifiedDonorReads(read.copy(readRecords = emptyList()), donor, listOf(chapter)))
        check(!BridgeRecoveryPolicy.hasVerifiedDonorReads(read, donor.copy(url = "/other"), listOf(chapter)))
    }
}
