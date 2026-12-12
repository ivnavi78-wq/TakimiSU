package exh.log

// KMK -->
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import tachiyomi.core.common.util.system.logcat
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Never inspect the URL, headers, payload or exception text. Leave streaming bodies untouched. */
internal class NetworkSummaryInterceptor(
    private val detailed: Boolean,
    private val write: (String) -> Unit,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000L
        val response = try {
            chain.proceed(chain.request())
        } catch (error: IOException) {
            val kind = when {
                chain.call().isCanceled() -> "cancelled"
                error is SocketTimeoutException -> "timeout"
                error is UnknownHostException -> "dns"
                error is SSLException -> "tls"
                else -> "io"
            }
            write("HTTP failure=$kind elapsedMs=${elapsed()}")
            throw error
        }
        val transport = if (detailed) " protocol=${response.protocol} tls=${response.handshake != null}" else ""
        write("HTTP status=${response.code} elapsedMs=${elapsed()}$transport")
        return response
    }
}

fun OkHttpClient.Builder.maybeInjectEHLogger(): OkHttpClient.Builder {
    if (EHLogLevel.isExtraLogging() && networkInterceptors().none { it is NetworkSummaryInterceptor }) {
        addNetworkInterceptor(NetworkSummaryInterceptor(EHLogLevel.isExtremeLogging()) { message -> logcat { message } })
    }
    return this
}
// KMK <--
