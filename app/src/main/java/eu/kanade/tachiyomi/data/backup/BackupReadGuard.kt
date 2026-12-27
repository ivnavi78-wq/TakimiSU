package eu.kanade.tachiyomi.data.backup

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.Closeable
import java.io.InterruptedIOException

// KMK -->
/**
 * Keep reads on the caller's thread. Only the cancellation observer runs elsewhere.
 * A SAF proxy can look like a regular file and block even after a successful poll.
 */
internal class BackupReadGuard(
    private val idleMillis: Long,
    private val checkCancelled: () -> Unit,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) : Closeable {
    private val observer = CoroutineScope(Dispatchers.IO)
    private var abort: (() -> Unit)? = null
    private var started = 0L
    private var failure: Exception? = null

    init {
        require(idleMillis > 0L)
        observer.launch {
            while (isActive) {
                delay(minOf(250L, idleMillis))
                val interrupt = stalledOperation() ?: continue
                // Never hold the state lock while signalling a remote provider or closing an fd.
                try {
                    interrupt()
                } catch (_: Exception) {
                    // The caller owns cleanup and reports the original interruption.
                }
                break
            }
        }
    }

    @Synchronized
    private fun stalledOperation(): (() -> Unit)? {
        val active = abort ?: return null
        return if (operationFailure() != null) active else null
    }

    // Caller holds the lock. The first failure wins even when interrupting the provider takes time.
    private fun operationFailure(): Exception? {
        failure?.let { return it }
        try {
            checkCancelled()
            if (clock() - started >= idleMillis) failure = InterruptedIOException("Backup provider stalled")
        } catch (error: Exception) {
            failure = error
        }
        return failure
    }

    fun <T> during(interrupt: () -> Unit, operation: () -> T): T {
        synchronized(this) {
            failure?.let { throw it }
            check(abort == null)
            started = clock()
            abort = interrupt
        }
        try {
            return operation()
        } finally {
            synchronized(this) {
                abort = null
                // EOF, late bytes or a provider error can arrive before the next observer tick.
                operationFailure()?.let { throw it }
            }
        }
    }

    override fun close() = observer.cancel()
}
// KMK <--
