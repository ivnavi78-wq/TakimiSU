package eu.kanade.tachiyomi.network.interceptor

import android.os.SystemClock
import okhttp3.Interceptor
import okhttp3.Response
import java.io.IOException
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap

/** A locally deferred request, not a new server failure. Deadline uses elapsedRealtime. */
class HostCooldownException(
    val host: String,
    val httpCode: Int,
    val untilElapsedMillis: Long,
) : IOException("Host cooldown (HTTP $httpCode)")

/**
 * Shared server-requested cooldown across clients and extensions using NetworkHelper.
 * No extra pacing for healthy hosts, and no sleeping on OkHttp dispatcher threads.
 */
internal class HostCooldownInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val host = request.url.host
        val now = SystemClock.elapsedRealtime()
        // Read and remove expired state atomically; do not miss a concurrent extension.
        val limit = cooldowns.computeIfPresent(host) { _, existing ->
            existing.takeIf { it.until > now }
        }
        if (limit != null) {
            throw HostCooldownException(host, limit.code, limit.until)
        }
        val response = chain.proceed(request)
        val duration = cooldownDurationMillis(response.code, response.header("Retry-After"))
        if (duration > 0L) {
            val deadline = SystemClock.elapsedRealtime() + duration
            cooldowns.compute(host) { _, existing ->
                if (existing != null && existing.until >= deadline) {
                    existing
                } else {
                    Cooldown(deadline, response.code)
                }
            }
        }
        return response
    }

    companion object {
        private data class Cooldown(val until: Long, val code: Int)
        private val cooldowns = ConcurrentHashMap<String, Cooldown>()

        internal fun cooldownDurationMillis(code: Int, value: String?, nowMillis: Long = System.currentTimeMillis()): Long =
            when (code) {
                429 -> maxOf(60_000L, parseRetryAfterMillis(value, nowMillis) ?: 0L)
                503 -> parseRetryAfterMillis(value, nowMillis) ?: 0L
                else -> 0L
            }

        internal fun parseRetryAfterMillis(value: String?, nowMillis: Long = System.currentTimeMillis()): Long? {
            val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val maximum = Long.MAX_VALUE / 4
            if (text.all { it in '0'..'9' }) {
                val seconds = text.toLongOrNull() ?: return maximum
                return seconds.coerceAtMost(maximum / 1000L) * 1000L
            }
            return runCatching {
                val deadline = ZonedDateTime.parse(text, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
                if (deadline <= nowMillis) {
                    0L
                } else {
                    // Subtraction can overflow with malformed or extreme timestamps.
                    val difference = deadline - nowMillis
                    if (difference < 0L) maximum else difference.coerceAtMost(maximum)
                }
            }.getOrNull()
        }
    }
}
