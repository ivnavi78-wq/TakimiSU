package eu.kanade.tachiyomi.r7a

import com.elvishew.xlog.XLog
import eu.kanade.tachiyomi.network.NetworkHelper
import exh.log.xLogE
import exh.log.xLogJson
import exh.log.xLogW
import exh.log.xLogXML
import logcat.LogPriority
import okhttp3.Request
import org.junit.Test
import tachiyomi.core.common.util.system.logcat
import timber.log.Timber
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

// KMK -->
/** Synthetic traffic only. The runner checks actual Android output, including both logging libraries. */
class NetworkPrivacyTest {
    @Test
    fun protectNetworkMessages() {
        val marker = "fixture-log-private-82fc9"
        val target = "http://127.0.0.1:18673/privacy/start?query=$marker"
        val visited = mutableListOf<String>()
        val client = Injekt.get<NetworkHelper>().client.newBuilder()
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                check(request.url.host == "127.0.0.1" && request.url.port == 18673)
                visited.add(request.url.encodedPath)
                chain.proceed(request)
            }
            .build()
        val request = Request.Builder().url(target)
            .header("Authorization", "Bearer $marker")
            .header("Cookie", "id=$marker")
            .build()
        client.newCall(request).execute().use { response ->
            check(response.code == 200 && response.body.string() == marker)
        }
        check(visited == listOf("/privacy/start", "/privacy/finish"))
        val failure = IOException(marker, IllegalStateException(target))
        logcat(LogPriority.ERROR, failure) { "Request failed" }
        logcat(LogPriority.ERROR) { "url=$target" }
        logcat(LogPriority.WARN, tag = target) { "Redirect" }
        xLogE("GET $target", failure)
        xLogW("Authorization: Bearer $marker")
        xLogE("error\n$marker")
        xLogJson("{\"data\":\"$marker\"")
        xLogXML("<document>$marker")
        XLog.tag(target).build().e("Redirect")
        Timber.tag(target).e(failure, "Redirect")
        Timber.tag("PrivacyTest").e("Authorization: Bearer $marker")
        // Positive controls make a missing printer or truncated log window a test failure.
        Timber.tag("PrivacyTest").e("r2-timber-control")
        xLogE("r2-xlog-control")
        logcat(LogPriority.WARN) { "r2-logcat-control" }
    }
}
// KMK <--
