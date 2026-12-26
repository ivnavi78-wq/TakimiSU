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
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

// KMK --> Some extensions call execute() while constructing their Observable, before any Rx subscription exists.
object LibraryCallCancellation : EventListener.Factory {
    // A title may make concurrent calls. This is its last observed event, not a URL or a failure cause.
    enum class Event { STARTED, DNS, CONNECT, REQUEST, RESPONSE, COMPLETE, REJECTED, FAILED }

    private class Owner(val job: Job, val onEvent: ((Event) -> Unit)?)
    private val owner = ThreadLocal<Owner?>()

    @OptIn(InternalCoroutinesApi::class)
    suspend fun <T> duringFetch(
        onCancelling: (() -> Unit)? = null,
        onEvent: ((Event) -> Unit)? = null,
        block: suspend () -> T,
    ): T {
        val context = currentCoroutineContext()
        val observer = onCancelling?.let { mark ->
            context.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) mark()
            }
        }
        return try {
            withContext(owner.asContextElement(Owner(context.job, onEvent))) { block() }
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
        private var report: ((Event) -> Unit)? = null
        private var handle: DisposableHandle? = null
        private var successful = false

        // The job cannot finish until execute() returns, so detach the socket as soon as cancellation starts.
        @OptIn(InternalCoroutinesApi::class)
        override fun callStart(call: Call) {
            val fetch = owner.get() ?: return
            report = fetch.onEvent
            report?.invoke(Event.STARTED)
            handle = fetch.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) call.cancel()
            }
        }

        override fun dnsStart(call: Call, domainName: String) {
            report?.invoke(Event.DNS)
        }

        override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
            report?.invoke(Event.CONNECT)
        }

        override fun requestHeadersEnd(call: Call, request: Request) {
            report?.invoke(Event.REQUEST)
        }

        override fun responseHeadersEnd(call: Call, response: Response) {
            successful = response.isSuccessful
            report?.invoke(Event.RESPONSE)
        }

        override fun cacheHit(call: Call, response: Response) {
            successful = response.isSuccessful
        }

        override fun callEnd(call: Call) = release(call, if (successful) Event.COMPLETE else Event.REJECTED)

        override fun callFailed(call: Call, ioe: IOException) = release(call, Event.FAILED)

        private fun release(call: Call, event: Event) {
            if (!call.isCanceled()) report?.invoke(event)
            report = null
            handle?.dispose()
            handle = null
        }
    }
}
// KMK <--
