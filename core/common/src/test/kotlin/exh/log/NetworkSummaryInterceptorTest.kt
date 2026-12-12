package exh.log

// KMK -->
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.SocketTimeoutException

class NetworkSummaryInterceptorTest {
    private val request = Request.Builder()
        .url("https://private.invalid/secret?token=secret")
        .header("Cookie", "session=secret")
        .header("Authorization", "Bearer secret")
        .post("secret".toRequestBody())
        .build()

    @Test
    fun `both levels only emit approved metadata and leave the response readable`() {
        for (detailed in listOf(true, false)) {
            val lines = mutableListOf<String>()
            val client = OkHttpClient.Builder()
                .addInterceptor(NetworkSummaryInterceptor(detailed) { lines.add(it) })
                .addInterceptor { chain ->
                    Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(403).message("secret").header("Set-Cookie", "session=secret")
                        .body("private reply".toResponseBody()).build()
                }.build()
            client.newCall(request).execute().use { assertEquals("private reply", it.body.string()) }
            val suffix = if (detailed) " protocol=http/1.1 tls=false" else ""
            assertTrue(lines.single().matches(Regex("HTTP status=403 elapsedMs=[0-9]+$suffix")))
        }
    }

    @Test
    fun `failure preserves the original exception without printing its contents`() {
        val lines = mutableListOf<String>()
        val problem = SocketTimeoutException("secret")
        val client = OkHttpClient.Builder()
            .addInterceptor(NetworkSummaryInterceptor(true) { lines.add(it) })
            .addInterceptor { throw problem }.build()
        assertSame(problem, assertThrows(SocketTimeoutException::class.java) { client.newCall(request).execute() })
        assertTrue(lines.single().matches(Regex("HTTP failure=timeout elapsedMs=[0-9]+")))
    }
}
// KMK <--
