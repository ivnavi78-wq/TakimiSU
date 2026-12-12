package eu.kanade.tachiyomi.network

import kotlinx.coroutines.DisposableHandle
import kotlinx.coroutines.InternalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.asContextElement
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.EventListener
import java.io.IOException

// KMK --> Some extensions call execute() while constructing their Observable, before any Rx subscription exists.
object LibraryCallCancellation : EventListener.Factory {
    private val owner = ThreadLocal<Job?>()

    @OptIn(InternalCoroutinesApi::class)
    suspend fun <T> duringFetch(onCancelling: (() -> Unit)? = null, block: suspend () -> T): T {
        val context = currentCoroutineContext()
        val observer = onCancelling?.let { mark ->
            context.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) mark()
            }
        }
        return try {
            withContext(owner.asContextElement(context.job)) { block() }
        } catch (e: Exception) {
            // Call.cancel() can surface as IOException. Preserve the caller's timeout or external cancellation.
            context.ensureActive()
            throw e
        } finally {
            observer?.dispose()
        }
    }

    override fun create(call: Call): EventListener = if (owner.get() == null) EventListener.NONE else Listener()

    private class Listener : EventListener() {
        private var handle: DisposableHandle? = null

        // The job cannot finish until execute() returns, so detach the socket as soon as cancellation starts.
        @OptIn(InternalCoroutinesApi::class)
        override fun callStart(call: Call) {
            handle = owner.get()?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) call.cancel()
            }
        }

        override fun callEnd(call: Call) = release()

        override fun callFailed(call: Call, ioe: IOException) = release()

        private fun release() {
            handle?.dispose()
            handle = null
        }
    }
}
// KMK <--
