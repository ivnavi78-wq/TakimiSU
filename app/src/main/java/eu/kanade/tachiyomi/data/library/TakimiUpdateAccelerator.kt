package eu.kanade.tachiyomi.data.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.NoChaptersException
import tachiyomi.domain.source.model.SourceNotInstalledException
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.net.ConnectException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

object TakimiUpdateAccelerator {
    const val CONCURRENT_SOURCES_KEY = "takimisu_update_concurrent_sources_v1"
    const val PER_SOURCE_CONCURRENCY_KEY = "takimisu_update_per_source_concurrency_v1"
    const val MANGA_TIMEOUT_SEC_KEY = "takimisu_update_manga_timeout_sec_v1"
    const val CIRCUIT_BREAKER_ENABLED_KEY = "takimisu_update_circuit_breaker_v1"
    const val CIRCUIT_BREAKER_THRESHOLD_KEY = "takimisu_update_cb_threshold_v1"
    const val SMART_WINDOW_ENABLED_KEY = "takimisu_update_smart_window_v1"

    const val CIRCUIT_BREAKER_SKIP_MESSAGE = "Источник временно недоступен (пропущено предохранителем)"

    fun getConcurrentSources(preferenceStore: PreferenceStore = Injekt.get()): Int {
        return preferenceStore.getInt(CONCURRENT_SOURCES_KEY, 8).get().coerceIn(3, 16)
    }

    fun getPerSourceConcurrency(preferenceStore: PreferenceStore = Injekt.get()): Int {
        return preferenceStore.getInt(PER_SOURCE_CONCURRENCY_KEY, 2).get().coerceIn(1, 4)
    }

    fun getMangaTimeoutMillis(preferenceStore: PreferenceStore = Injekt.get()): Long {
        val sec = preferenceStore.getInt(MANGA_TIMEOUT_SEC_KEY, 20).get()
        return if (sec <= 0) 0L else sec.coerceIn(8, 120) * 1000L
    }

    fun isCircuitBreakerEnabled(preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        return preferenceStore.getBoolean(CIRCUIT_BREAKER_ENABLED_KEY, true).get()
    }

    fun getCircuitBreakerThreshold(preferenceStore: PreferenceStore = Injekt.get()): Int {
        return preferenceStore.getInt(CIRCUIT_BREAKER_THRESHOLD_KEY, 3).get().coerceIn(2, 10)
    }

    fun isSmartWindowEnabled(preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        return preferenceStore.getBoolean(SMART_WINDOW_ENABLED_KEY, false).get()
    }

    fun isRateLimitOrCloudflareError(e: Throwable, message: String?): Boolean {
        if (e is CancellationException) return false
        val msg = (message ?: e.message).orEmpty().lowercase()
        return Regex("""\b429\b""").containsMatchIn(msg) ||
            "too many requests" in msg ||
            "rate limit" in msg ||
            "cloudflare" in msg ||
            "just a moment" in msg ||
            "challenge" in msg ||
            "ddos" in msg ||
            "captcha" in msg
    }

    /**
     * Предохранитель срабатывает ТОЛЬКО на сетевые обрывы, таймауты и 5xx ошибки сервера.
     * На 404/битый URL, 451, отсутствие глав и ошибки авторизации НЕ срабатывает,
     * чтобы несколько старых ссылок не останавливали обновление здоровых тайтлов этого же сайта.
     */
    fun isCircuitBreakerTrippableError(e: Throwable, message: String?): Boolean {
        if (e is NoChaptersException || e is SourceNotInstalledException) return false
        if (e is CancellationException && e !is TimeoutCancellationException) return false
        if (isRateLimitOrCloudflareError(e, message)) return true
        val msg = (message ?: e.message).orEmpty().lowercase()
        if (
            Regex("""\b(?:401|403|404|410|451)\b""").containsMatchIn(msg) ||
            "not found" in msg ||
            "url серии изменился" in msg ||
            "старого api" in msg ||
            "авториз" in msg ||
            "login" in msg ||
            "webview" in msg
        ) {
            return false
        }
        if (
            e is TimeoutCancellationException ||
            e is SocketTimeoutException ||
            e is UnknownHostException ||
            e is ConnectException ||
            e is SocketException
        ) {
            return true
        }
        return "502" in msg ||
            "503" in msg ||
            "504" in msg ||
            "520" in msg ||
            "521" in msg ||
            "522" in msg ||
            "523" in msg ||
            "524" in msg ||
            "525" in msg ||
            "526" in msg ||
            "500" in msg ||
            "bad gateway" in msg ||
            "gateway timeout" in msg ||
            "service unavailable" in msg ||
            "timed out" in msg ||
            "timeout" in msg ||
            "таймаут" in msg ||
            "connection reset" in msg ||
            "connection refused" in msg ||
            "unable to resolve host" in msg ||
            "failed to connect" in msg ||
            "broken pipe" in msg ||
            "unexpected end of stream" in msg
    }
}
