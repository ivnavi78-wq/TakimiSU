package eu.kanade.tachiyomi.network.interceptor

import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.util.system.isOutdated
import eu.kanade.tachiyomi.util.system.toWebViewHeaders
import eu.kanade.tachiyomi.util.system.toast
import logcat.LogPriority
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.Lock
import java.util.concurrent.locks.ReentrantReadWriteLock

class CloudflareInterceptor(
    private val context: Context,
    private val cookieManager: AndroidCookieJar,
    defaultUserAgentProvider: () -> String,
) : WebViewInterceptor(context, defaultUserAgentProvider) {

    private val executor = ContextCompat.getMainExecutor(context)

    // Requests to a host share its lock while a challenge is solved under it alone, so concurrent requests wait for
    // one WebView instead of each opening their own
    private val hostLocks = ConcurrentHashMap<String, ReentrantReadWriteLock>()

    // KMK -->
    // How many times a challenge was solved, or failed, for each host. Only changed under the host's write lock.
    private val solveAttempts = ConcurrentHashMap<String, Int>()
    // KMK <--

    private val listenerScript = """
        addEventListener("message", ({data}) => {
            if (data?.source === "cloudflare-challenge") {
                mihon?.postMessage(data.event);
            }
        })
    """.trimIndent()

    override fun shouldIntercept(response: Response): Boolean {
        // Check if Cloudflare anti-bot is on
        // Checking the cf-mitigated header is the official way to detect a Cloudflare challenge:
        // https://developers.cloudflare.com/cloudflare-challenges/challenge-types/challenge-pages/detect-response/
        return response.header("cf-mitigated") == "challenge" && response.header("Server") in SERVER_CHECK
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val lock = hostLocks.computeIfAbsent(request.url.host) { ReentrantReadWriteLock() }

        // KMK -->
        val host = request.url.host
        val (response, clearance, attempt) = withCancellableLock(lock.readLock(), chain.call()::isCanceled) {
            val response = chain.proceed(request)
            try {
                if (!shouldIntercept(response)) return response
                Triple(response, clearance(request.url), solveAttempts[host])
            } catch (e: Exception) {
                response.close()
                if (e is IOException) throw e
                throw IOException("Challenge response inspection failed", e)
            }
        }
        // KMK <--

        // write releases the read hold of a request made from within another to the same host, like an extension
        // refreshing a token, which would otherwise wait on itself
        try {
            lock.withCancellableWrite(chain.call()::isCanceled) {
                if (chain.call().isCanceled()) {
                    response.close()
                    throw InterruptedIOException("Request cancelled")
                }
                // Another request may have solved the challenge while this one waited
                if (isCleared(request.url, clearance)) {
                    response.close()
                } else {
                    // KMK -->
                    // Another request tried to solve it while this one waited and failed, so opening another WebView for
                    // the same challenge would only fail again after keeping every request to the host waiting
                    if (solveAttempts[host] != attempt) {
                        response.close()
                        throw IOException(context.stringResource(MR.strings.information_cloudflare_bypass_failure))
                    }
                    // KMK <--
                    val webViewReady = try {
                        prepareWebView()
                    } catch (e: Exception) {
                        response.close()
                        throw IOException("WebView initialization failed", e)
                    }
                    if (!webViewReady) return response
                    // KMK -->
                    try {
                        solve(request, response, clearance, chain.call())
                    } finally {
                        solveAttempts.merge(host, 1, Int::plus)
                    }
                    // KMK <--
                }
            }
        } catch (e: Exception) {
            response.close()
            throw e
        }

        if (chain.call().isCanceled()) throw InterruptedIOException("Request cancelled")
        return chain.proceed(request)
    }

    override fun intercept(chain: Interceptor.Chain, request: Request, response: Response): Response {
        solve(request, response, clearance(request.url), chain.call())
        return chain.proceed(request)
    }

    private fun clearance(url: HttpUrl): String? {
        return cookieManager.get(url).firstOrNull { it.name == "cf_clearance" }?.value
    }

    private fun isCleared(url: HttpUrl, previousClearance: String?): Boolean {
        val clearance = clearance(url)
        return !clearance.isNullOrBlank() && clearance != previousClearance
    }

    private fun solve(request: Request, response: Response, clearance: String?, call: Call) {
        try {
            response.close()
            if (call.isCanceled()) throw InterruptedIOException("Request cancelled")
            cookieManager.remove(request.url, COOKIE_NAMES, 0)
            resolveWithWebView(request, clearance, call)
        }
        // Because OkHttp's enqueue only handles IOExceptions, wrap the exception so that
        // we don't crash the entire app
        catch (e: CloudflareBypassException) {
            throw IOException(context.stringResource(MR.strings.information_cloudflare_bypass_failure), e)
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException(e)
        }
    }

    private fun resolveWithWebView(originalRequest: Request, originalClearance: String?, call: Call) {
        // We need to lock this thread until the WebView finds the challenge solution url, because
        // OkHttp doesn't support asynchronous interceptors.
        val latch = CountDownLatch(1)
        val finished = AtomicBoolean(false)
        val cloudflareBypassed = AtomicBoolean(false)

        var webview: WebView? = null
        var listenerScriptHandler: ScriptHandler? = null
        val useIsolatedWorld = WebViewFeature.isFeatureSupported(WebViewFeature.JS_INJECTION_IN_FRAME_AND_WORLD)

        var challengeFound = false
        var challengeFailed = false
        var isRenderProcessGone = false

        val origRequestUrl = originalRequest.url.toString()
        // A WebView can only load a page with GET, and loading the url of another method usually reaches an
        // endpoint that answers GET without a challenge to solve. The clearance covers the whole site, so it's
        // earned on the site's root page instead.
        val challengeUrl = if (originalRequest.method == "GET") {
            origRequestUrl
        } else {
            originalRequest.url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString()
        }
        val headers = originalRequest.headers.toWebViewHeaders()

        try {
            executor.execute {
                if (finished.get() || call.isCanceled()) {
                    latch.countDown()
                    return@execute
                }
                try {
                    val view = createWebView(originalRequest)
                    webview = view

                    fun onChallengeEvent(event: String) {
                        if (finished.get()) return
                        when (event) {
                            // The challenge cannot be solved non-interactively, abort.
                            "interactiveBegin" -> latch.countDown()
                            "fail" -> {
                                challengeFailed = true
                                latch.countDown()
                            }
                        }
                    }

                    if (useIsolatedWorld) {
                        // An isolated world keeps the bridge out of the page's reach
                        val world = WebViewCompat.getExecutionWorld(view, "mihon")
                        val origins = setOf(originalRequest.url.origin())
                        WebViewCompat.addWebMessageListener(view, "mihon", origins, world) { _, message, _, isMainFrame, _ ->
                            if (isMainFrame) message.data?.let(::onChallengeEvent)
                        }
                        listenerScriptHandler = WebViewCompat.addJavaScriptOnEvent(
                            view,
                            listenerScript,
                            WebViewCompat.INJECTION_EVENT_DOCUMENT_START,
                            origins,
                            world,
                        )
                    } else {
                        view.addJavascriptInterface(
                            object {
                                @Suppress("unused")
                                @JavascriptInterface
                                fun postMessage(event: String) {
                                    // KMK -->
                                    // WebView calls this on its JavaBridge thread: handle the event on the main thread, as
                                    // the isolated-world listener does, so onPageFinished sees what it sets
                                    executor.execute { onChallengeEvent(event) }
                                    // KMK <--
                                }
                            },
                            "mihon",
                        )
                    }

                    view.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            if (finished.get()) return
                            if (!challengeFailed && isCleared(originalRequest.url, originalClearance)) {
                                cloudflareBypassed.set(true)
                                latch.countDown()
                            }

                            if (url == challengeUrl) {
                                if (!challengeFound) {
                                    // The first request didn't return the challenge, abort.
                                    latch.countDown()
                                } else if (!useIsolatedWorld) {
                                    view.evaluateJavascript(listenerScript, null)
                                }
                            }
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            errorResponse: WebResourceResponse?,
                        ) {
                            if (finished.get()) return
                            if (request?.isForMainFrame == true) {
                                if (errorResponse?.responseHeaders["cf-mitigated"] == "challenge") {
                                    // Found the Cloudflare challenge page.
                                    challengeFound = true
                                } else {
                                    // Unlock thread, the challenge wasn't found.
                                    latch.countDown()
                                }
                            }
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            // Not handling it kills the app, failing the bypass is enough
                            logcat(LogPriority.ERROR) {
                                "WebView renderer gone during Cloudflare bypass: crashed=${detail.didCrash()}, " +
                                    "priority=${detail.rendererPriorityAtExit()}"
                            }
                            isRenderProcessGone = true
                            latch.countDown()
                            return true
                        }
                    }

                    if (!finished.get() && !call.isCanceled()) {
                        view.loadUrl(challengeUrl, headers)
                    } else {
                        latch.countDown()
                    }
                } catch (_: Exception) {
                    // A setup failure must release the waiting network request, not crash the UI thread.
                    logcat(LogPriority.WARN) { "WebView setup failed" }
                    latch.countDown()
                }
            }

            awaitWebViewCompletion(latch, call::isCanceled)
            finished.set(true)
            if (call.isCanceled()) throw InterruptedIOException("Request cancelled")
            if (!cloudflareBypassed.get()) {
                cookieManager.remove(originalRequest.url, COOKIE_NAMES, 0)
                throw CloudflareBypassException()
            }
        } finally {
            finished.set(true)
            executor.execute {
                val view = webview ?: return@execute
                try {
                    // Only destroy may be called once the renderer is gone.
                    if (!isRenderProcessGone) {
                        if (!cloudflareBypassed.get() && !call.isCanceled() && view.isOutdated()) {
                            context.toast(MR.strings.information_webview_outdated, Toast.LENGTH_LONG)
                        }
                        if (useIsolatedWorld) {
                            WebViewCompat.removeWebMessageListener(
                                view,
                                WebViewCompat.getExecutionWorld(view, "mihon"),
                                "mihon",
                            )
                        } else {
                            view.removeJavascriptInterface("mihon")
                        }
                        listenerScriptHandler?.remove()
                        view.stopLoading()
                    }
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "WebView cleanup failed" }
                } finally {
                    try {
                        view.destroy()
                    } catch (_: Exception) {
                        logcat(LogPriority.WARN) { "WebView destroy failed" }
                    }
                    webview = null
                }
            }
        }
    }
}

// An origin rule without a port only matches the scheme's default one
private fun HttpUrl.origin(): String {
    return if (port == HttpUrl.defaultPort(scheme)) "$scheme://$host" else "$scheme://$host:$port"
}

private val SERVER_CHECK = arrayOf("cloudflare-nginx", "cloudflare")
private val COOKIE_NAMES = listOf("cf_clearance")

private class CloudflareBypassException : Exception()

/** Poll while waiting for a host lock so an OkHttp cancellation can release the queued call. */
internal inline fun <T> withCancellableLock(lock: Lock, isCancelled: () -> Boolean, action: () -> T): T {
    while (true) {
        if (isCancelled()) throw InterruptedIOException("Request cancelled")
        val acquired = try {
            lock.tryLock(100L, TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Request interrupted").apply { initCause(e) }
        }
        if (!acquired) continue
        try {
            if (isCancelled()) throw InterruptedIOException("Request cancelled")
            return action()
        } finally {
            lock.unlock()
        }
    }
}

internal inline fun <T> ReentrantReadWriteLock.withCancellableWrite(isCancelled: () -> Boolean, action: () -> T): T {
    // Preserve Kotlin's write-lock upgrade semantics for nested same-host requests.
    val readLock = readLock()
    val readHolds = if (writeHoldCount == 0) readHoldCount else 0
    repeat(readHolds) { readLock.unlock() }
    var restored = false
    try {
        return withCancellableLock(writeLock(), isCancelled) {
            try {
                action()
            } finally {
                repeat(readHolds) { readLock.lock() }
                restored = true
            }
        }
    } finally {
        // If cancelled before acquiring the write lock, the outer call still owns its original read holds.
        if (!restored) repeat(readHolds) { readLock.lock() }
    }
}

/** Wait off the main thread, without ignoring cancellation or extending the existing timeout. */
internal fun awaitWebViewCompletion(
    latch: CountDownLatch,
    isCancelled: () -> Boolean,
    timeoutMillis: Long = 30_000L,
) {
    val started = System.nanoTime()
    while (true) {
        if (isCancelled()) throw InterruptedIOException("Request cancelled")
        val remaining = timeoutMillis - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)
        if (remaining <= 0L) return
        val completed = try {
            latch.await(minOf(remaining, 100L), TimeUnit.MILLISECONDS)
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Request interrupted").apply { initCause(e) }
        }
        if (isCancelled()) throw InterruptedIOException("Request cancelled")
        if (completed) return
    }
}
