package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

// KMK -->
class RadarScanGateTest {
    @Test
    fun aTapInterruptsOnlyTheMatchingLookupAndLeavesTheBatchAlive() = runTest {
        val gate = RadarScanGate()
        val released = CompletableDeferred<Unit>()
        val batch = async(start = CoroutineStart.UNDISPATCHED) {
            val result = gate.withLock(1, foreground = false, superseded = "skip") {
                try {
                    awaitCancellation()
                } finally {
                    released.complete(Unit)
                }
            }
            check(result == "skip")
            gate.withLock(2, foreground = false, superseded = "skip") { "next" }
        }
        val follower = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withLock(1, foreground = false, superseded = "skip") { error("stale request started") }
        }
        val other = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withLock(3, foreground = false, superseded = "skip") { awaitCancellation() }
        }
        check(
            gate.withLock(1, foreground = true, superseded = "skip") {
                check(released.isCompleted)
                "manual"
            } == "manual",
        )
        check(follower.await() == "skip" && batch.await() == "next" && other.isActive)
        other.cancelAndJoin()
        check(other.isCancelled)
    }

    @Test
    fun twoForegroundActionsNeverCancelEachOther() = runTest {
        val gate = RadarScanGate()
        val done = CompletableDeferred<Unit>()
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withLock(1, foreground = true, superseded = false) {
                done.await()
                true
            }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            gate.withLock(1, foreground = true, superseded = false) { true }
        }
        check(first.isActive && second.isActive)
        done.complete(Unit)
        check(first.await() && second.await())
    }
}
// KMK <--
