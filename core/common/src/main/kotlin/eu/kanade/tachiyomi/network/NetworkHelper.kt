package eu.kanade.tachiyomi.network

import android.content.Context
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import eu.kanade.tachiyomi.network.interceptor.HostCooldownInterceptor
import eu.kanade.tachiyomi.network.interceptor.MangaDexUserAgentInterceptor
import eu.kanade.tachiyomi.network.interceptor.UncaughtExceptionInterceptor
import eu.kanade.tachiyomi.network.interceptor.UserAgentInterceptor
import exh.log.EHLogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import logcat.LogPriority
import okhttp3.Cache
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Headers
import okhttp3.OkHttpClient
import okhttp3.Response
import okio.IOException
import tachiyomi.core.common.util.system.logcat
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.pow
import kotlin.random.Random

/* SY --> */ open /* SY <-- */ class NetworkHelper(
    private val context: Context,
    private val preferences: NetworkPreferences,
) {

    /* SY --> */ open /* SY <-- */val cookieJar = AndroidCookieJar()

    // TakimiSU v2.4.2 --> Balanced pool: fast parallel sources without hammering a single host
    private val sharedDispatcher = Dispatcher().apply {
        maxRequests = 64
        maxRequestsPerHost = 6
    }
    private val sharedConnectionPool = ConnectionPool(16, 5, TimeUnit.MINUTES)
    private val sharedCache by lazy { Cache(File(context.cacheDir, "network_cache"), 5L * 1024 * 1024) }
    // TakimiSU v2.4.2 <--

    /**
     * Timeout in unit of seconds.
     */
    private /* KMK --> */ fun /* KMK <-- */ clientBuilder(
        // KMK -->
        connectTimeout: Long = 30,
        readTimeout: Long = 30,
        callTimeout: Long = 120,
        // KMK <--
    ): OkHttpClient.Builder = run {
        val builder = OkHttpClient.Builder()
            .dispatcher(sharedDispatcher)
            .connectionPool(sharedConnectionPool)
            // KMK -->
            .eventListenerFactory(LibraryCallCancellation)
            // KMK <--
            .cookieJar(cookieJar)
            // KMK -->
            .connectTimeout(connectTimeout, TimeUnit.SECONDS)
            .readTimeout(readTimeout, TimeUnit.SECONDS)
            .callTimeout(callTimeout, TimeUnit.SECONDS)
            // KMK <--
            .cache(sharedCache)
            .addInterceptor(UncaughtExceptionInterceptor())
            .addNetworkInterceptor(HostCooldownInterceptor())
            // KMK -->
            .addUserAgentInterceptors(::defaultUserAgentProvider)
        // KMK <--

        // KMK -->
        if (EHLogLevel.isExtraLogging()) {
            // KMK <--
            // Inherited verbose HTTP logging exposed raw URLs, cookies and other headers.
            // Keep extra logging useful without recording request identity or payloads.
            builder.addNetworkInterceptor { chain ->
                val started = android.os.SystemClock.elapsedRealtime()
                val response = chain.proceed(chain.request())
                val elapsed = android.os.SystemClock.elapsedRealtime() - started
                logcat { "HTTP status=${response.code} elapsedMs=$elapsed" }
                response
            }
        }

        when (preferences.dohProvider().get()) {
            PREF_DOH_CLOUDFLARE -> builder.dohCloudflare()
            PREF_DOH_GOOGLE -> builder.dohGoogle()
            PREF_DOH_ADGUARD -> builder.dohAdGuard()
            PREF_DOH_QUAD9 -> builder.dohQuad9()
            PREF_DOH_ALIDNS -> builder.dohAliDNS()
            PREF_DOH_DNSPOD -> builder.dohDNSPod()
            PREF_DOH_360 -> builder.doh360()
            PREF_DOH_QUAD101 -> builder.dohQuad101()
            PREF_DOH_MULLVAD -> builder.dohMullvad()
            PREF_DOH_CONTROLD -> builder.dohControlD()
            PREF_DOH_NJALLA -> builder.dohNajalla()
            PREF_DOH_SHECAN -> builder.dohShecan()
            else -> builder
        }
    }

    /* SY --> */ open /* SY <-- */ val client /* KMK --> */ by lazy /* KMK <-- */ {
        clientBuilder()
            .addInterceptor(
                CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider),
            )
            .build()
    }

    // KMK -->
    /**
     * Timeout in unit of seconds.
     */
    private fun clientWithTimeOut(
        connectTimeout: Long = 30,
        readTimeout: Long = 30,
        callTimeout: Long = 120,
    ) = clientBuilder(connectTimeout, readTimeout, callTimeout)
        .addInterceptor(
            CloudflareInterceptor(context, cookieJar, ::defaultUserAgentProvider),
        )
        .build()

    /**
     * Allow to download a big file with retry & resume capability because
     * normally it would get a Timeout exception.
     */
    fun downloadFileWithResume(url: String, outputFile: File, progressListener: ProgressListener) =
        kotlinx.coroutines.runBlocking {
            downloadFileWithResumeCancellable(url, outputFile, progressListener)
        }

    suspend fun downloadFileWithResumeCancellable(url: String, outputFile: File, progressListener: ProgressListener): Unit = withContext(Dispatchers.IO) {
        val downloadContext = currentCoroutineContext()
        downloadContext.ensureActive()
        val client = clientWithTimeOut(
            callTimeout = 120,
        )

        // Resume only within this invocation and only with a strong entity validator.
        // An old update.apk may belong to a different release.
        RandomAccessFile(outputFile, "rw").use { it.setLength(0L) }
        var validator: String? = null
        var expectedTotal: Long? = null

        repeat(MAX_RETRY) { attempt ->
            currentCoroutineContext().ensureActive()
            try {
                if (expectedTotal?.let { outputFile.length() >= it } == true) {
                    validator = null
                    expectedTotal = null
                }
                val downloadedBytes = if (validator != null) outputFile.length() else 0L
                val headers = Headers.Builder().add("Accept-Encoding", "identity")
                if (downloadedBytes > 0L) {
                    headers.add("Range", "bytes=$downloadedBytes-")
                    headers.add("If-Range", checkNotNull(validator))
                }
                val request = GET(url = url, headers = headers.build())
                val call = client.newCachelessCallWithProgress(request, progressListener)
                val result = suspendCancellableCoroutine<Unit> { continuation ->
                    continuation.invokeOnCancellation { call.cancel() }
                    try {
                        downloadContext.ensureActive()
                        call.execute().use { response ->
                            downloadContext.ensureActive()
                            if (response.code == 429 || (response.code == 503 && response.header("Retry-After") != null) ||
                                (response.code in 400..499 && response.code != 416)
                            ) {
                                throw NonRetryableDownloadException(response.code)
                            }
                            if ((response.code == 200 || response.code == 206) &&
                                response.header("Content-Encoding")?.equals("identity", ignoreCase = true) == false
                            ) {
                                validator = null
                                expectedTotal = null
                                throw IOException("Unexpected download content encoding")
                            }
                            val responseTag = response.header("ETag")?.takeIf { it.startsWith("\"") && it.endsWith("\"") }
                            when (response.code) {
                                200 -> {
                                    // Invalidate the old partial entity before recording a new validator.
                                    validator = null
                                    expectedTotal = null
                                    RandomAccessFile(outputFile, "rw").use { it.setLength(0L) }
                                    validator = responseTag
                                    expectedTotal = response.body.contentLength().takeIf { it >= 0L }
                                    saveResponseToFile(response, outputFile, 0L, expectedTotal) { downloadContext.ensureActive() }
                                }
                                206 -> {
                                    val range = Regex("""bytes (\d+)-(\d+)/(\d+)""")
                                        .matchEntire(response.header("Content-Range").orEmpty())
                                    val start = range?.groupValues?.get(1)?.toLongOrNull()
                                    val end = range?.groupValues?.get(2)?.toLongOrNull()
                                    val total = range?.groupValues?.get(3)?.toLongOrNull()
                                    if (downloadedBytes == 0L || start != downloadedBytes ||
                                        end == null || total == null || end < downloadedBytes ||
                                        end != total - 1L || responseTag != validator ||
                                        (expectedTotal != null && total != expectedTotal)
                                    ) {
                                        validator = null
                                        expectedTotal = null
                                        throw IOException("Invalid resumed response")
                                    }
                                    expectedTotal = total
                                    saveResponseToFile(response, outputFile, downloadedBytes, expectedTotal) { downloadContext.ensureActive() }
                                }
                                416 -> {
                                    validator = null
                                    expectedTotal = null
                                    throw IOException("Range not satisfiable")
                                }
                                else -> throw IOException("Unexpected HTTP response: ${response.code}")
                            }
                            downloadContext.ensureActive()
                            val actual = outputFile.length()
                            if (actual <= 0L || expectedTotal?.let { it != actual } == true) {
                                if (expectedTotal?.let { actual > it } == true) validator = null
                                throw IOException("Incomplete or invalid download")
                            }
                        }
                        continuation.resume(Unit)
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
                return@withContext result
            } catch (e: IOException) {
                currentCoroutineContext().ensureActive()
                if (e is NonRetryableDownloadException || generateSequence<Throwable>(e) { cause ->
                        cause.cause?.takeUnless { it === cause }
                    }.take(8).any { it is HostCooldownException }
                ) {
                    throw e
                }
                logcat(LogPriority.ERROR) { "Download interrupted" }
                if (attempt == MAX_RETRY - 1) throw e
                delay(calculateExponentialBackoff(attempt))
            }
        }
        throw IOException("Max retry attempts reached.")
    }

    private class NonRetryableDownloadException(code: Int) : IOException("HTTP $code: download deferred or rejected")

    // Helper function to save data incrementally
    private fun saveResponseToFile(
        response: Response,
        outputFile: File,
        startPosition: Long,
        expectedTotal: Long?,
        checkActive: () -> Unit,
    ) {
        val body = response.body

        // Use RandomAccessFile to write from specific position
        RandomAccessFile(outputFile, "rw").use { file ->
            file.setLength(startPosition)
            file.seek(startPosition)
            body.byteStream().use { input ->
                val buffer = ByteArray(8 * 1024)
                var written = startPosition
                while (true) {
                    checkActive()
                    val bytesRead = input.read(buffer)
                    if (bytesRead == -1) break
                    checkActive()
                    if (expectedTotal != null && bytesRead.toLong() > expectedTotal - written) {
                        throw IOException("Download exceeded expected length")
                    }
                    file.write(buffer, 0, bytesRead)
                    written += bytesRead
                }
            }
        }
    }

    // Helper function to calculate exponential backoff with jitter
    private fun calculateExponentialBackoff(attempt: Int, baseDelay: Long = 1000L, maxDelay: Long = 32000L): Long {
        // Calculate the exponential delay
        val delay = baseDelay * 2.0.pow(attempt).toLong()
        logcat(LogPriority.ERROR) { "Exponential backoff delay: $delay ms" }
        // Apply jitter by adding a random value to avoid synchronized retries in distributed systems
        return (delay + Random.nextLong(0, 1000)).coerceAtMost(maxDelay)
    }
    // KMK <--

    /**
     * @deprecated Since extension-lib 1.5
     */
    @Deprecated("The regular client handles Cloudflare by default", ReplaceWith("client"))
    @Suppress("UNUSED")
    /* SY --> */
    open /* SY <-- */val cloudflareClient: OkHttpClient
        get() = client

    fun defaultUserAgentProvider() = preferences.defaultUserAgent().get().trim()

    companion object {
        // KMK -->
        private const val MAX_RETRY = 5

        /**
         * Adds the User-Agent interceptors in the order the shared client needs: [MangaDexUserAgentInterceptor]
         * first, because MangaDex challenges the default browser User-Agent and [UserAgentInterceptor] only fills
         * in a User-Agent that is still missing.
         */
        internal fun OkHttpClient.Builder.addUserAgentInterceptors(
            defaultUserAgentProvider: () -> String,
        ): OkHttpClient.Builder = this
            .addInterceptor(MangaDexUserAgentInterceptor())
            .addInterceptor(UserAgentInterceptor(defaultUserAgentProvider))
        // KMK <--
    }
}
