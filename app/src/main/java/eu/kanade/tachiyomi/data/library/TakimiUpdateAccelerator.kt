package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.MangaUpdateAccess
import eu.kanade.tachiyomi.network.SourceFailureSignal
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

    // 0 is adaptive; existing explicitly chosen fixed counts are not migrated.
    const val ADAPTIVE_SOURCE_CONCURRENCY = 0

    fun getSourceConcurrencySetting(preferenceStore: PreferenceStore = Injekt.get()): Int {
        return preferenceStore.getInt(PER_SOURCE_CONCURRENCY_KEY, ADAPTIVE_SOURCE_CONCURRENCY).get().coerceIn(0, 4)
    }

    fun getPerSourceConcurrency(preferenceStore: PreferenceStore = Injekt.get()): Int =
        baseSourceConcurrency(getSourceConcurrencySetting(preferenceStore))

    internal fun baseSourceConcurrency(setting: Int): Int =
        if (setting == ADAPTIVE_SOURCE_CONCURRENCY) 2 else setting.coerceIn(1, 4)

    // KMK -->
    // A source carrying at least a third of the run can outlast several smaller queues combined.
    internal fun isLargeQueue(queued: Int, total: Int): Boolean =
        queued > 0 && queued * 3L >= total

    internal fun canAddTailWorker(
        remainingSources: Int,
        healthyStreak: Int,
        backoffActive: Boolean,
        spareCapacityForLargeQueue: Boolean = false,
    ): Boolean = remainingSources > 0 && (remainingSources <= 2 || spareCapacityForLargeQueue) &&
        healthyStreak >= 8 && !backoffActive
    // KMK <--

    // KMK -->
    internal fun fetchBudget(store: PreferenceStore) = LibraryFetchBudget.fromSeconds(
        store.getInt(MANGA_TIMEOUT_SEC_KEY, LibraryFetchBudget.AUTO).get(),
    )

    internal const val REMANGA_CLASS = MangaUpdateAccess.REMANGA

    /** KeiSource ReManga shares mutable branch and title maps and paginates within getMangaUpdate. */
    internal fun sourceWorkers(setting: Int, implementation: String?, parent: String?): Int =
        if (setting == ADAPTIVE_SOURCE_CONCURRENCY && implementation == REMANGA_CLASS && parent == MangaUpdateAccess.KEI_SOURCE) {
            1
        } else {
            baseSourceConcurrency(setting)
        }
    // KMK <--

    fun isCircuitBreakerEnabled(preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        return preferenceStore.getBoolean(CIRCUIT_BREAKER_ENABLED_KEY, true).get()
    }

    fun getCircuitBreakerThreshold(preferenceStore: PreferenceStore = Injekt.get()): Int {
        return preferenceStore.getInt(CIRCUIT_BREAKER_THRESHOLD_KEY, 3).get().coerceIn(2, 10)
    }

    /** Manual chapter refresh honors the requested scope, not automatic scheduling filters. */
    internal fun activeSmartRestrictions(automaticChapterUpdate: Boolean, configured: Set<String>): Set<String> =
        if (automaticChapterUpdate) configured else emptySet()

    fun isSmartWindowEnabled(preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        return preferenceStore.getBoolean(SMART_WINDOW_ENABLED_KEY, false).get()
    }

    fun isRateLimitOrCloudflareError(e: Throwable, @Suppress("UNUSED_PARAMETER") message: String?): Boolean {
        if (e is CancellationException) return false
        val signal = SourceFailureSignal.from(e)
        return !signal.deferred && (signal.rateLimited || signal.challenge)
    }

    /**
     * Предохранитель срабатывает ТОЛЬКО на сетевые обрывы, таймауты и 5xx ошибки сервера.
     * На 404/битый URL, 451, отсутствие глав и ошибки авторизации НЕ срабатывает,
     * чтобы несколько старых ссылок не останавливали обновление здоровых тайтлов этого же сайта.
     */
    fun isCircuitBreakerTrippableError(e: Throwable, message: String?): Boolean {
        if (e is NoChaptersException || e is SourceNotInstalledException) return false
        if (e is CancellationException && e !is TimeoutCancellationException) return false
        val signal = SourceFailureSignal.from(e)
        if (signal.deferred) return false
        if (signal.rateLimited || signal.challenge) return true
        if (signal.authentication || signal.httpCode in setOf(401, 403, 404, 410, 451)) return false
        if (signal.httpCode?.let { it in 500..599 } == true) return true
        val msg = (message ?: e.message).orEmpty().lowercase()
        if (
            Regex("""\b(?:401|403|404|410|451)\b""").containsMatchIn(msg) ||
            "not found" in msg ||
            // KMK -->
            SourceFailureSignal.indicatesObsoleteUrl(msg) ||
            // KMK <--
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
        return "bad gateway" in msg ||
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
