package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.LibraryCallCancellation
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

// KMK -->
internal class LibraryFetchDeadline(
    val lastHttpEvent: LibraryCallCancellation.Event? = null,
    val idle: Boolean = false,
) : SocketTimeoutException("Таймаут запроса источника")

/** One execution per title. Successful pages extend the idle window, never the total ceiling. */
internal data class LibraryFetchBudget(val totalMillis: Long, val idleMillis: Long = 0L) {
    companion object {
        // Outside the existing fixed range (8..120). Zero still disables the title deadline.
        const val AUTO = -2

        fun fromSeconds(seconds: Int): LibraryFetchBudget = when {
            seconds == AUTO -> LibraryFetchBudget(120_000L, 35_000L)
            seconds <= 0 -> LibraryFetchBudget(0L)
            else -> LibraryFetchBudget(seconds.coerceIn(8, 120) * 1000L)
        }
    }

    suspend fun <T : Any> run(
        onCancelling: (() -> Unit)? = null,
        onEvent: ((LibraryCallCancellation.Event) -> Unit)? = null,
        onNotFound: ((LibraryCallCancellation.NotFoundStage) -> Unit)? = null,
        clock: () -> Long = { System.nanoTime() / 1_000_000L },
        watchdog: CoroutineDispatcher = Dispatchers.Default,
        fetch: suspend ((LibraryCallCancellation.Event) -> Unit) -> T,
    ): T {
        val progress = AtomicLong(if (idleMillis > 0) clock() else 0L)
        val last = AtomicReference<LibraryCallCancellation.Event>()
        val observe: (LibraryCallCancellation.Event) -> Unit = { event ->
            if (idleMillis > 0 && event == LibraryCallCancellation.Event.COMPLETE) {
                progress.accumulateAndGet(clock(), ::maxOf)
            }
            last.set(event)
            onEvent?.invoke(event)
        }

        suspend fun request() = LibraryCallCancellation.duringFetch(onCancelling, observe, onNotFound) { fetch(observe) }
        if (totalMillis == 0L) return request()
        return withTimeoutOrNull(totalMillis) {
            if (idleMillis == 0L) return@withTimeoutOrNull request()
            coroutineScope {
                // An extension can block in execute() before it returns its Observable.
                // A sibling on another dispatcher can cancel that socket even then.
                val timer = launch(watchdog) {
                    while (true) {
                        val remaining = idleMillis - (clock() - progress.get())
                        when {
                            remaining > 0L -> delay(remaining)
                            // A successful large page can stream for more than 35 s. Its socket
                            // read timeout and the aggregate ceiling still apply during transfer.
                            last.get() == LibraryCallCancellation.Event.READING -> delay(idleMillis)
                            else -> throw LibraryFetchDeadline(last.get(), idle = true)
                        }
                    }
                }
                try {
                    request()
                } finally {
                    timer.cancel()
                }
            }
        } ?: throw LibraryFetchDeadline(last.get())
    }
}
// KMK <--
