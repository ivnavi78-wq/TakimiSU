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
    enum class Event { STARTED, DNS, CONNECT, REQUEST, RESPONSE, READING, COMPLETE, REJECTED, FAILED }

    enum class NotFoundStage { TITLE, CHAPTERS, SEARCH, OTHER }

    private class Owner(
        val job: Job,
        val onEvent: ((Event) -> Unit)?,
        val onNotFound: ((NotFoundStage) -> Unit)?,
    )
    private val owner = ThreadLocal<Owner?>()

    @OptIn(InternalCoroutinesApi::class)
    suspend fun <T> duringFetch(
        onCancelling: (() -> Unit)? = null,
        onEvent: ((Event) -> Unit)? = null,
        onNotFound: ((NotFoundStage) -> Unit)? = null,
        block: suspend () -> T,
    ): T {
        val context = currentCoroutineContext()
        val observer = onCancelling?.let { mark ->
            context.job.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
                if (cause != null) mark()
            }
        }
        return try {
            withContext(owner.asContextElement(Owner(context.job, onEvent, onNotFound))) { block() }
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
        private var onNotFound: ((NotFoundStage) -> Unit)? = null
        private var notFound: NotFoundStage? = null
        private var handle: DisposableHandle? = null
        private var successful = false

        // The job cannot finish until execute() returns, so detach the socket as soon as cancellation starts.
        @OptIn(InternalCoroutinesApi::class)
        override fun callStart(call: Call) {
            val fetch = owner.get() ?: return
            report = fetch.onEvent
            onNotFound = fetch.onNotFound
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
            observe(response)
            report?.invoke(Event.RESPONSE)
        }

        override fun responseBodyStart(call: Call) {
            if (successful) report?.invoke(Event.READING)
        }

        override fun cacheHit(call: Call, response: Response) = observe(response)

        private fun observe(response: Response) {
            successful = response.isSuccessful
            // A retry or redirect may replace the response. Retain only the final coarse stage.
            notFound = if (onNotFound != null && response.code == 404) {
                val path = response.request.url.encodedPath
                when {
                    path == "/api/v2/titles/chapters" || path.startsWith("/api/v2/titles/chapters/") -> NotFoundStage.CHAPTERS
                    path.startsWith("/api/v2/titles/") -> NotFoundStage.TITLE
                    path.startsWith("/api/v2/search/") -> NotFoundStage.SEARCH
                    else -> NotFoundStage.OTHER
                }
            } else {
                null
            }
        }

        override fun callEnd(call: Call) = release(call, if (successful) Event.COMPLETE else Event.REJECTED)

        override fun callFailed(call: Call, ioe: IOException) = release(call, Event.FAILED)

        private fun release(call: Call, event: Event) {
            if (!call.isCanceled()) {
                if (event == Event.REJECTED) notFound?.let { onNotFound?.invoke(it) }
                report?.invoke(event)
            }
            report = null
            onNotFound = null
            handle?.dispose()
            handle = null
        }
    }
}
// KMK <--
