package eu.kanade.tachiyomi.data.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID

@Serializable
internal data class LibraryUpdateSummary(
    val elapsedMillis: Long,
    val queued: Int,
    val successful: Int,
    val deferred: Int,
    val skipped: Int,
    val failed: Int,
    val newTitles: Int,
    val newChapters: Long,
    val status: String,
    val automatic: Boolean? = null,
    val sourceCount: Int? = null,
    val concurrentSources: Int? = null,
    val perSourceConcurrency: Int? = null,
    val titleTimeoutMillis: Long? = null,
    val deferredReasons: Map<String, Int> = emptyMap(),
    val circuitBreakerEnabled: Boolean? = null,
    val circuitBreakerThreshold: Int? = null,
    val sourceDeferrals: List<SourceDeferral> = emptyList(),
    val failureReasons: Map<String, Int> = emptyMap(),
    val versionCode: Int? = null,
    val librarySize: Int? = null,
    val selectedScopeSize: Int? = null,
    val queueExclusions: Map<String, Int> = emptyMap(),
    val authenticationReasons: Map<String, Int> = emptyMap(),
    val selectionScope: String? = null,
    val scopeExclusions: Map<String, Int> = emptyMap(),
    val sourceTimings: List<SourceTiming> = emptyList(),
    val adaptiveSourceConcurrency: Boolean? = null,
    // KMK -->
    val predictionMillis: Long? = null,
    val selectionMillis: Long? = null,
    val fetchDetails: Boolean? = null,
    val tail: Tail? = null,
    // Titles that entered refresh after eligibility and identity checks, including cancelled attempts.
    val attempted: Int? = null,
    val foregroundRequestAccepted: Boolean? = null,
    val power: LibraryPowerReport? = null,
    // KMK <--
) {
    // KMK --> The end time is absent if the update stopped before the final outcome.
    @Serializable
    data class Tail(
        val reachedAtMillis: Long,
        val remaining: Int,
        val sources: Int,
        val largestQueue: Int,
        val durationMillis: Long? = null,
    )

    @Serializable
    data class Latency(val samples: Int, val p50: Long, val p95: Long, val p99: Long) {
        companion object {
            fun from(values: Collection<Long>): Latency? {
                if (values.isEmpty()) return null
                val sorted = values.sorted()
                fun rank(percent: Int) = sorted[(sorted.size * percent - 1) / 100]
                return Latency(sorted.size, rank(50), rank(95), rank(99))
            }
        }
    }
    // KMK <--

    @Serializable
    data class SourceDeferral(val queued: Int, val reasons: Map<String, Int>)

    @Serializable
    data class SourceTiming(
        val queued: Int,
        val waitMillis: Long,
        val elapsedMillis: Long,
        val throttledTitles: Int,
        val effectiveConcurrency: Int,
        val phases: Map<String, PhaseTiming> = emptyMap(),
        // KMK --> Null preserves the unknown status of reports created before this field existed.
        val completed: Boolean? = null,
        val remoteLatency: Latency? = null,
        val failureReasons: Map<String, Int> = emptyMap(),
        val remoteFailureDetails: Map<String, Int> = emptyMap(),
        val power: LibraryPowerSplit? = null,
        val fetchTiming: LibraryFetchReport? = null,
        // KMK <--
    )

    @Serializable
    data class PhaseTiming(val count: Long, val workerMillis: Long)

    val unfinished: Int get() = (queued - successful - deferred - skipped - failed).coerceAtLeast(0)

    fun deferredReasonText(): String = if (deferredReasons.isEmpty()) {
        if (deferred > 0) "Причины не записаны в этой версии отчёта" else "Нет отложенных"
    } else {
        deferredReasons.entries.sortedByDescending { it.value }.joinToString("\n") { (reason, count) ->
            val label = libraryUpdateDeferredReasonLabel(reason)
            "$label: $count"
        }
    }

    // KMK -->
    fun failureReasonText(
        labels: Map<String, String> = emptyMap(),
        reasons: Map<String, Int> = failureReasons,
    ): String = reasons.entries.sortedByDescending { it.value }.joinToString("\n") { (reason, count) ->
        // KMK <--
        val label = labels[reason] ?: when (reason) {
            "authentication" -> "Требуется вход"
            "empty_chapters" -> "Источник не вернул главы"
            "missing_source" -> "Расширение недоступно"
            "timeout" -> "Таймаут сетевого запроса"
            "io" -> "Ошибка ввода-вывода"
            "local_update" -> "Ошибка локальной обработки глав"
            "other" -> "Другая ошибка"
            else -> if (reason.startsWith("http_")) "HTTP ${reason.removePrefix("http_")}" else "Неуточнённая ошибка"
        }
        "$label: $count"
    }.ifBlank { "Причины не записаны в этой версии отчёта" }

    fun queueSelectionText(): String? {
        val library = librarySize ?: return null
        val scope = selectedScopeSize ?: return null
        val labels = mapOf(
            "fetch_once" to "Только однократная загрузка",
            "completed" to "Завершённые",
            "unread" to "Есть непрочитанные главы",
            "not_started" to "Чтение не начато",
            "manual_only" to "Только ручное обновление",
            "release_period" to "Вне периода релиза",
            "smart_window" to "Вне умного окна",
            "excluded_source" to "Исключённые источники",
        )
        return buildString {
            val scopeLabel = when (selectionScope) {
                "all_library" -> "Вся библиотека (вручную)"
                "selected_titles" -> "Выбранные тайтлы / умная полка"
                "category" -> "Текущая категория"
                "library_categories" -> "Библиотека с настройками категорий"
                "group" -> "Текущая группа"
                else -> "Область не записана"
            }
            append("Обновление: $scopeLabel")
            if (predictionMillis != null && selectionMillis != null) {
                append("\nПроверка прогноза: $predictionMillis мс · Подбор тайтлов: $selectionMillis мс")
            }
            append("\nВ библиотеке: $library · выбрано: $scope")
            append("\nНе входят в выборку: ${(library - scope).coerceAtLeast(0)}")
            scopeExclusions.forEach { (reason, count) ->
                val label = when (reason) {
                    "excluded_category" -> "Исключённые категории"
                    "not_included_category" -> "Не включены в категории обновления"
                    else -> reason
                }
                append("\n$label: $count")
            }
            append("\nИсключено до очереди: ${queueExclusions.values.sum()}")
            queueExclusions.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                append("\n${labels[reason] ?: reason}: $count")
            }
        }
    }

    fun displayText(): String {
        val seconds = elapsedMillis / 1000
        val duration = "${seconds / 60} мин ${seconds % 60} с"
        val state = when (status) {
            "completed" -> if (failed + deferred + unfinished > 0) "Завершено частично" else "Завершено"
            "cancelled" -> "Отменено"
            else -> "Прервано ошибкой"
        }
        return "$state • $duration\nВ очереди: $queued • Успешно: $successful\nОтложено: $deferred • Пропущено: $skipped • Ошибки: $failed\nНе завершено: $unfinished • Новых непрочитанных глав: $newChapters (тайтлов: $newTitles)"
    }

    companion object {
        private val key = Preference.appStateKey("takimisu_last_library_update_summary_v1")

        fun preference(store: PreferenceStore) = store.getString(key, "")

        private fun historyPreference(store: PreferenceStore) = store.getString(Preference.appStateKey("takimisu_update_history_v1"), "")
        private val historySerializer = kotlinx.serialization.builtins.ListSerializer(serializer())
        private fun readHistory(store: PreferenceStore) = runCatching {
            Json.decodeFromString(historySerializer, historyPreference(store).get())
        }.getOrDefault(emptyList())

        fun history(store: PreferenceStore, consent: String): List<LibraryUpdateSummary> = synchronized(lock) {
            if (consent.isEmpty() || consentPreference(store).get() != consent) return@synchronized emptyList()
            readHistory(store)
        }

        fun decode(raw: String): LibraryUpdateSummary? =
            runCatching { Json.decodeFromString(serializer(), raw) }.getOrNull()

        private val consentKey = Preference.appStateKey("takimisu_update_diagnostics_consent_v1")
        private val lock = Any()

        // KMK --> Source identities only label this process's current report on the device.
        private data class LocalSources(val consent: String, val encodedReport: String, val ids: List<Long>)
        private var localSources: LocalSources? = null

        fun localSourceIds(consent: String, encodedReport: String): List<Long> = synchronized(lock) {
            localSources?.takeIf { it.consent == consent && it.encodedReport == encodedReport }?.ids.orEmpty()
        }
        // KMK <--

        // A new token on each enable or clear prevents an in-flight update from
        // recreating a report after consent was withdrawn or data was deleted.
        fun consentPreference(store: PreferenceStore) = store.getString(consentKey, "")

        // KMK -->
        fun setEnabled(store: PreferenceStore, enabled: Boolean): Boolean = synchronized(lock) {
            resetLocked(store, enabled)
        }

        fun clear(store: PreferenceStore): Boolean = synchronized(lock) {
            resetLocked(store, consentPreference(store).get().isNotEmpty())
        }

        // A force-stop can interrupt apply() between the last measurement and consent revocation.
        private fun resetLocked(store: PreferenceStore, enabled: Boolean): Boolean {
            localSources = null
            val keys = TakimiTimings.clearMemoryAndListKeys(store) +
                listOf(key, historyPreference(store).key(), TakimiManualDiagnostics.key)
            val next = if (enabled) UUID.randomUUID().toString() else null
            if (store is AndroidPreferenceStore) {
                if (store.replaceStringCommitted(consentKey, next, keys)) return true
                // SharedPreferences updates memory even when the disk commit fails.
                // Do not continue recording with a token that was never confirmed.
                consentPreference(store).delete()
                return false
            }
            keys.forEach { store.getString(it, "").delete() }
            val pref = consentPreference(store)
            if (next == null) pref.delete() else pref.set(next)
            return pref.get() == next.orEmpty()
        }
        // KMK <--

        fun begin(store: PreferenceStore): String? = synchronized(lock) {
            consentPreference(store).get().takeIf { it.isNotEmpty() }.also {
                if (it == null) preference(store).delete()
            }
        }

        internal fun withConsent(store: PreferenceStore, token: String, action: () -> Unit) = synchronized(lock) {
            if (token.isNotEmpty() && consentPreference(store).get() == token) action()
        }

        fun save(
            store: PreferenceStore,
            token: String,
            summary: LibraryUpdateSummary,
            localSourceIds: List<Long> = emptyList(),
        ) = synchronized(lock) {
            if (token.isNotEmpty() && consentPreference(store).get() == token) {
                val previous = decode(preference(store).get())
                // KMK --> The current report stays separate. Do not rewrite history for every small retry.
                if (previous != null && (previous.versionCode != summary.versionCode || previous.isManualRun || summary.isManualRun)) {
                    val history = readHistory(store)
                    val archive = summary.archiveAfter(previous, history)
                    if (archive != history) historyPreference(store).set(Json.encodeToString(historySerializer, archive))
                }
                // KMK <--
                val encoded = Json.encodeToString(serializer(), summary)
                localSources = LocalSources(token, encoded, localSourceIds.toList())
                preference(store).set(encoded)
            }
        }
    }
}

// KMK --> Keep two completed whole-library runs including the latest, plus one report per older build.
private val LibraryUpdateSummary.isManualRun: Boolean
    get() = versionCode != null && automatic == false && selectionScope == "all_library" &&
        status == "completed" && queued > 0 && unfinished == 0 && attempted != null && attempted > 0

internal fun LibraryUpdateSummary.archiveAfter(
    previous: LibraryUpdateSummary,
    history: List<LibraryUpdateSummary>,
): List<LibraryUpdateSummary> {
    val reports = listOf(previous) + history
    val sameBuild = reports.filter { it.versionCode == versionCode && it.isManualRun }
    val older = reports.filter { it.versionCode != versionCode }.distinctBy { it.versionCode }.take(2)
    return sameBuild.take(if (isManualRun) 1 else 2) + older
}

internal fun LibraryUpdateSummary.manualRuns(history: List<LibraryUpdateSummary>): List<LibraryUpdateSummary> =
    (listOf(this) + history).filter { it.versionCode == versionCode && it.isManualRun }.take(2)
// KMK <--

internal fun libraryUpdateDeferredReasonLabel(reason: String): String = when (reason) {
    "offline" -> "Нет подключения к сети"
    "source_cooldown" -> "Активная пауза источника (причина не уточнена)"
    "rate_limit_cooldown" -> "Активная пауза HTTP 429"
    "challenge_cooldown" -> "Активная пауза защиты сайта"
    "host_cooldown" -> "Активная серверная пауза домена"
    "server_retry_after" -> "Сервер запросил ожидание (Retry-After)"
    "circuit_breaker" -> "Предохранитель сетевых ошибок"
    "limiter_defer" -> "Ограничитель запросов / авторизации"
    "rate_limit" -> "Лимит запросов"
    "challenge" -> "Защита сайта"
    "access_denied" -> "Ограничение доступа"
    else -> "Другая временная блокировка"
}
