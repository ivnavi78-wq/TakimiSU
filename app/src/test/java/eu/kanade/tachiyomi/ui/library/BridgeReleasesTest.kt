package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import java.io.IOException

// KMK -->
class BridgeReleasesTest {
    private val first = Chapter.create().copy(
        id = 11,
        mangaId = 5,
        url = "/eight",
        name = "Chapter 8",
        chapterNumber = 8.0,
        scanlator = "A",
    )
    private val next = first.copy(id = 12, url = "/nine", name = "Chapter 9", chapterNumber = 9.0)
    private val releases = listOf(next, first)
    private val read = first.copy(read = true)

    @Test
    fun transientFailureRetriesOnlyThisBridge() = runBlocking {
        var attempts = 0
        var persisted = releases
        val result = unreadAfterBridge(
            5,
            releases,
            reconcile = {
                if (++attempts == 1) throw IOException()
                persisted = listOf(next, read)
                setOf(read)
            },
            readBack = { persisted },
        )
        assertEquals(2, attempts)
        assertEquals(listOf(next), result)
    }

    @Test
    fun successfulTransactionIsEvidenceWhenReadBackFailsButANewerSnapshotWins() = runBlocking {
        assertEquals(listOf(next), unreadAfterBridge(5, releases, { setOf(read) }, { throw IOException() }))
        assertEquals(releases, unreadAfterBridge(5, releases, { setOf(read) }, { releases }))
        assertEquals(releases, unreadAfterBridge(5, releases, { setOf(read.copy(url = "/other")) }, { throw IOException() }))
    }

    @Test
    fun concurrentCommitCountsEvenIfThisCallAppliedNothing() = runBlocking {
        val result = unreadAfterBridge(5, releases, { emptySet() }, { listOf(read, next) })
        assertEquals(listOf(next), result)
    }

    @Test
    fun persistentFailureSuppressesOnlyConfirmedReadsAndNeverAnotherOwner() = runBlocking {
        var attempts = 0
        val other = first.copy(mangaId = 8)
        val result = unreadAfterBridge(
            5,
            releases + other,
            reconcile = {
                attempts++
                throw IOException()
            },
            readBack = { listOf(read, next, other.copy(read = true)) },
        )
        assertEquals(2, attempts)
        assertEquals(listOf(next, other), result)
    }

    @Test
    fun unknownReadStateKeepsNewChaptersInTheirOriginalOrder() = runBlocking {
        assertEquals(releases, unreadAfterBridge(5, releases, { throw IOException() }, { throw IOException() }))
        assertEquals(releases, unreadAfterBridge(5, releases, { emptySet() }, { releases }))
        for (changed in listOf(
            read.copy(mangaId = 8),
            read.copy(url = "/other"),
            read.copy(name = "Other"),
            read.copy(chapterNumber = 7.0),
            read.copy(scanlator = "B"),
            read.copy(id = 14),
        )) {
            assertEquals(releases, unreadAfterBridge(5, releases, { emptySet() }, { listOf(changed) }))
        }
    }

    @Test
    fun cancellationStopsBeforeRetryAndIsNeverTreatedAsAnUnreadResult() {
        var attempts = 0
        assertThrows(CancellationException::class.java) {
            runBlocking {
                unreadAfterBridge(5, releases, {
                    attempts++
                    throw CancellationException()
                }, { error("Unexpected read") })
            }
        }
        assertEquals(1, attempts)
        assertThrows(CancellationException::class.java) {
            runBlocking {
                unreadAfterBridge(5, releases, { emptySet() }, { throw CancellationException() })
            }
        }
    }
}
// KMK <--
