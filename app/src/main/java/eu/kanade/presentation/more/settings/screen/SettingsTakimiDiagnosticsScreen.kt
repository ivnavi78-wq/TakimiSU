package eu.kanade.presentation.more.settings.screen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.library.components.updateSourceName
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.writeDiagnosticDocument
import eu.kanade.tachiyomi.data.library.LibraryDiagnosticEvidence
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.TakimiManualDiagnostics
import eu.kanade.tachiyomi.data.library.TakimiManualDiagnostics.LibraryProbe
import eu.kanade.tachiyomi.data.library.TakimiManualDiagnostics.MemoryProbe
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.library.TakimiTimings.Metric
import eu.kanade.tachiyomi.data.library.manualRuns
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.util.collectAsState as collectPreference

internal object SettingsTakimiDiagnosticsScreen : Screen() {
    private const val MAX_CLIPBOARD_CHARS = 128 * 1024

    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiDiagnosticsScreen

    private enum class Check(val label: String, val instructions: String) {
        UPDATE("Обновление библиотеки", "Запустить одно обычное обновление, дождаться завершения и сверить отчёт. Не запускать повторные сканы подряд."),
        SCHEDULE("Планировщик", "Проверить умное окно, автоматические обновления и отмену. Убедиться, что задача не дублируется."),
        LIBRARY("Библиотека и интерфейс", "Прокрутить большую библиотеку, переключить категории, поиск, сортировку, плотность, ориентацию и тему. Проверить значки и мультивыбор."),
        STATISTICS("Статистика", "Открыть статистику, проверить обзор, историю за 7/30 дней, карту активности, жанры и источники. Сменить область учёта."),
        RADAR("Радар", "Проверить один тайтл и затем небольшой пакет. Сверить опережение и корректное поведение при паузе источника."),
        READER("Читалка", "Открыть главу, перелистать страницы, проверить вебтун, масштаб, автоскролл, переходы, повторное открытие и сохранение позиции."),
        DOWNLOAD("Загрузка главы", "Скачать одну главу, открыть её без сети, отменить другую загрузку и проверить очередь после повторного открытия приложения."),
        MIGRATION("Миграция и мосты", "На тестовом тайтле проверить перенос истории, метаданных, закладок, категорий и загрузок. Не использовать основной экземпляр."),
        BACKUP("Бэкап и восстановление", "Создать отдельный бэкап, проверить восстановление на тестовой копии и сверить количество тайтлов, историю и настройки."),
        SYNC("Синхронизация", "На тестовых данных проверить обмен и конфликт. Не перезаписывать основную библиотеку; не включать токены и имена в отчёт."),
        ARCHIVE("Архивы и локальные главы", "Открыть CBZ/ZIP/EPUB, сменить главу во время загрузки, проверить отмену и повторное открытие."),
        NETWORK("Сеть и ошибки", "Отключить сеть на одной операции, восстановить связь и проверить понятность ошибок и повтор. Не провоцировать лимиты запросов."),
        STARTUP("Запуск и фон", "Закрыть и снова открыть приложение, проверить обновление в фоне и возвращение в читалку. Время запуска и возврата измеряется автоматически. Закрытие процесса не считается временем в фоне."),
    }

    // KMK --> Include only the fixed checklist labels, never observations or measured values.
    internal val checkLabels by lazy { Check.entries.joinToString(" ") { it.label } }
    // KMK <--

    private fun metricsFor(check: Check): List<Metric> = when (check) {
        Check.UPDATE -> listOf(Metric.LIBRARY_UPDATE_MANUAL, Metric.LIBRARY_UPDATE_AUTO)
        Check.SCHEDULE -> listOf(Metric.LIBRARY_UPDATE_AUTO)
        Check.LIBRARY -> listOf(Metric.LIBRARY_FILTER, Metric.LIBRARY_SEARCH, Metric.LIBRARY_GROUP_SORT, Metric.DUPLICATE_SCAN, Metric.MAIN_FRAMES)
        Check.STATISTICS -> listOf(Metric.STATISTICS, Metric.STATS_ANALYTICS, Metric.STATS_SCANLATORS)
        Check.RADAR -> listOf(Metric.RADAR_SINGLE, Metric.RADAR_SCREEN_MANUAL, Metric.RADAR_SCREEN_AUTO, Metric.RADAR_BATCH)
        Check.READER -> listOf(Metric.CHAPTER_LOAD, Metric.READER_FIRST_IMAGE, Metric.READER_SELECTED_IMAGE, Metric.READER_FRAMES)
        Check.DOWNLOAD -> listOf(Metric.DOWNLOAD_WORKER, Metric.DOWNLOAD_CHAPTER)
        Check.MIGRATION -> listOf(Metric.MIGRATION_SEARCH, Metric.REPAIR_SEARCH, Metric.MIGRATION_MOVE, Metric.MIGRATION_COPY)
        Check.BACKUP -> listOf(Metric.BACKUP_CREATE, Metric.BACKUP_PAYLOAD, Metric.BACKUP_WRITE, Metric.BACKUP_VERIFY, Metric.BACKUP_RESTORE, Metric.BACKUP_FAILURE)
        Check.SYNC -> listOf(Metric.SYNC)
        Check.ARCHIVE, Check.NETWORK -> emptyList()
        Check.STARTUP -> listOf(Metric.APP_INITIALIZATION, Metric.PROCESS_FIRST_ACTIVITY_PREDRAW, Metric.SYSTEM_COLD_FIRST_FRAME, Metric.SYSTEM_STARTUP_STATUS, Metric.PROCESS_BACKGROUND)
    }

    private fun observationLabel(result: String?): String = when (result) {
        "pass" -> "Работает нормально"
        "fail" -> "Обнаружена проблема"
        "skip" -> "Пропущено"
        else -> "Не проверено"
    }

    // KMK -->
    @Composable
    private fun outcomeLabel(outcome: String): String = when (outcome) {
        "restored_partial_backup" -> stringResource(KMR.strings.takimi_restore_partial_title)
        "partial_backup" -> stringResource(KMR.strings.takimi_backup_partial_status)
        "worker_success" -> stringResource(KMR.strings.takimi_backup_success_status)
        // KMK <--
        "returned" -> "Операция завершилась"
        "cancelled" -> "Отменено"
        "threw", "worker_failure" -> "Ошибка выполнения"
        "retry" -> "Запланирован повтор"
        "frame_window" -> "Окно кадров записано"
        "snapshot" -> "Снимок записан"
        "record_unavailable" -> "Системный замер недоступен"
        "not_cold_activity" -> "Запуск не был холодным"
        "unresolved_references" -> "Не удалось сопоставить связи"
        // KMK -->
        "review_changed" -> stringResource(KMR.strings.transfer_review_changed)
        "missing_pages" -> stringResource(KMR.strings.reader_pages_missing)
        "null_page_data" -> stringResource(KMR.strings.reader_pages_invalid)
        // KMK <--
        "chapter_progress_conflict" -> "Конфликт прогресса глав"
        "sync_disabled" -> "Синхронизация отключена; запуск пропущен"
        "sync_offline" -> "Нет сети; повтор запланирован"
        "sync_manual_running" -> "Ручная синхронизация выполняется; повтор запланирован"
        "sync_mutation_busy" -> "Другая операция с данными выполняется; повтор запланирован"
        "sync_migration_pending" -> "Сначала необходимо завершить восстановление миграции"
        else -> eu.kanade.tachiyomi.data.sync.SyncStage.entries.firstOrNull { it.failureCode == outcome }
            ?.let { "Ошибка: ${it.label}" } ?: "Результат: $outcome"
    }

    private var manual by mutableStateOf(TakimiManualDiagnostics())
    private var sessionConsent by mutableStateOf("")

    private fun resetSession(store: PreferenceStore, consent: String) {
        manual = TakimiManualDiagnostics.read(store, consent)
        sessionConsent = consent
    }

    private suspend fun updateManual(
        store: PreferenceStore,
        consent: String,
        transform: (TakimiManualDiagnostics) -> TakimiManualDiagnostics,
    ): Boolean {
        if (sessionConsent != consent) return false
        val updated = withIOContext { TakimiManualDiagnostics.update(store, consent, transform) } ?: return false
        if (sessionConsent != consent || LibraryUpdateSummary.consentPreference(store).get() != consent) return false
        manual = updated
        return true
    }

    // KMK -->
    // A fresh snapshot from the window preparing this report, never a claim about earlier FPS.
    private fun displaySnapshot(display: android.view.Display?): JSONObject? {
        if (display == null || !display.isValid) return null
        return try {
            JSONObject().apply {
                put("adaptive_refresh", display.hasArrSupport())
                put("refresh_hz", display.refreshRate)
                put("render_rates_hz", JSONArray(display.supportedRefreshRates.toList()))
                if (Build.VERSION.SDK_INT >= 37) {
                    put(
                        "scroll_rate_thresholds",
                        JSONArray(
                            display.frameRateVelocityMapping.map {
                                JSONObject().put("dp_per_second", it.dpPerSecond).put("fps", it.framePerSecond)
                            },
                        ),
                    )
                }
            }
        } catch (_: Exception) {
            null
        }
    }
    // KMK <--

    private fun report(
        summary: LibraryUpdateSummary?,
        timings: Map<TakimiTimings.Metric, TakimiTimings.Bucket>,
        history: List<Pair<TakimiTimings.Metric, TakimiTimings.Bucket>>,
        updateHistory: List<LibraryUpdateSummary>,
        storageCost: TakimiTimings.StorageCost,
        libraryProbe: LibraryProbe?,
        memoryProbe: MemoryProbe?,
        observations: Map<String, String>,
        evidence: JSONObject,
        display: JSONObject?,
    ): String {
        val json = JSONObject()
            .put("schema", 5)
            .put("current_evidence", evidence)
            .put("display_at_export", display ?: JSONObject.NULL)
            .put("app_version", BuildConfig.VERSION_NAME)
            .put("version_code", BuildConfig.VERSION_CODE)
            .put("android_api", Build.VERSION.SDK_INT)
        // KMK -->
        fun eu.kanade.tachiyomi.data.library.LibraryPowerWindow.json() = JSONObject()
            .put("elapsed_ms", elapsedMillis)
            .put("successful", successful)
            .put("failed", failed)
            .put("timeouts", timedOut)
            .put("deferred", deferred)
            .put("skipped", skipped)
            .put("successful_per_minute", successesPerMinute ?: JSONObject.NULL)
        fun eu.kanade.tachiyomi.data.library.LibraryPowerSplit.json() = JSONObject()
            .put("interactive", interactive.json())
            .put("non_interactive", nonInteractive.json())
        fun TakimiTimings.Conditions.json() = JSONObject()
            .put("thermal_status", thermalStatus ?: JSONObject.NULL)
            .put("battery_temperature_tenths_c", batteryTemperatureTenthsC ?: JSONObject.NULL)
            .put("power_save", powerSave ?: JSONObject.NULL)
            .put("charging", charging ?: JSONObject.NULL)
            .put("transport", transport ?: JSONObject.NULL)
            .put("validated", validated ?: JSONObject.NULL)
            .put("metered", metered ?: JSONObject.NULL)
            .put("background_restricted", backgroundRestricted ?: JSONObject.NULL)
            .put("battery_exempt", batteryExempt ?: JSONObject.NULL)
        fun eu.kanade.tachiyomi.data.library.LibraryFetchReport.json() = JSONObject()
            .put("samples", samples)
            .put("max_elapsed_ms", maxElapsedMs)
            .put("max_awake_ms", maxAwakeMs)
            .put("sleep_at_least_100ms", withSleep)
            .put("max_sleep_ms", maxSleepMs)
            .put("app_deadlines", deadlines)
            .put("awake_overrun_gt_250ms", lateWhileAwake)
            .put("max_awake_overrun_ms", maxOverrunMs)
            .put("cancellations", cancellations)
            .put("cancel_return_gt_250ms", slowCancellations)
            .put("max_cancel_return_awake_ms", maxCancellationMs)
        fun LibraryUpdateSummary.Latency.json() = JSONObject()
            .put("samples", samples)
            .put("p50_ms", p50)
            .put("p95_ms", p95)
            .put("p99_ms", p99)
        // KMK <--
        fun updateJson(it: LibraryUpdateSummary): JSONObject = JSONObject()
            .put("scope", "chapter_update_phase")
            .put("elapsed_ms", it.elapsedMillis)
            // KMK -->
            .put("foreground_request_accepted", it.foregroundRequestAccepted ?: JSONObject.NULL)
            .put(
                "power",
                it.power?.let { power ->
                    power.windows.json()
                        .put("deep_sleep_ms", power.deepSleepMillis)
                        .put("device_idle_ms", power.idleModeMillis)
                        .put("power_save_ms", power.powerSaveMillis)
                        .put("interactive_transitions", power.transitions)
                        .put("conditions_at_start", power.start?.json() ?: JSONObject.NULL)
                        .put("conditions_at_end", power.end?.json() ?: JSONObject.NULL)
                } ?: JSONObject.NULL,
            )
            .put("fetch_details", it.fetchDetails ?: JSONObject.NULL)
            .put("attempted", it.attempted ?: JSONObject.NULL)
            .put(
                "last_30_percent",
                it.tail?.let { tail ->
                    JSONObject()
                        .put("reached_70_ms", tail.reachedAtMillis)
                        .put("remaining_titles", tail.remaining)
                        .put("remaining_sources", tail.sources)
                        .put("largest_queue", tail.largestQueue)
                        .put("duration_ms", tail.durationMillis ?: JSONObject.NULL)
                } ?: JSONObject.NULL,
            )
            .put("processed_per_minute", if (it.elapsedMillis > 0) (it.queued - it.unfinished) * 60_000.0 / it.elapsedMillis else JSONObject.NULL)
            // KMK <--
            .put("prediction_preflight_ms", it.predictionMillis ?: JSONObject.NULL)
            .put("queue_selection_ms", it.selectionMillis ?: JSONObject.NULL)
            .put("queued", it.queued)
            .put("library_size", it.librarySize ?: JSONObject.NULL)
            .put("selected_scope_size", it.selectedScopeSize ?: JSONObject.NULL)
            .put("selection_scope", it.selectionScope ?: JSONObject.NULL)
            .put("scope_exclusions", JSONObject(it.scopeExclusions))
            .put("queue_exclusions", JSONObject(it.queueExclusions))
            .put("successful", it.successful)
            .put("deferred", it.deferred)
            .put("skipped", it.skipped)
            .put("failed", it.failed)
            .put("unfinished", it.unfinished)
            .put("new_titles", it.newTitles)
            .put("new_chapters", it.newChapters)
            .put("status", if (it.status in setOf("completed", "cancelled", "failed")) it.status else "unknown")
            .put("automatic", it.automatic ?: JSONObject.NULL)
            .put("source_count", it.sourceCount ?: JSONObject.NULL)
            .put("concurrent_sources", it.concurrentSources ?: JSONObject.NULL)
            .put("per_source_concurrency", it.perSourceConcurrency ?: JSONObject.NULL)
            .put("adaptive_source_concurrency", it.adaptiveSourceConcurrency ?: JSONObject.NULL)
            .put("title_timeout_ms", it.titleTimeoutMillis ?: JSONObject.NULL)
            .put("circuit_breaker_enabled", it.circuitBreakerEnabled ?: JSONObject.NULL)
            .put("circuit_breaker_threshold", it.circuitBreakerThreshold ?: JSONObject.NULL)
            .put("deferred_reasons", JSONObject(it.deferredReasons))
            .put("failure_reasons", JSONObject(it.failureReasons))
            .put("authentication_reasons", JSONObject(it.authenticationReasons))
            .put("measured_version_code", it.versionCode ?: JSONObject.NULL)
            .put(
                "source_timings",
                JSONArray().apply {
                    it.sourceTimings.forEach { source ->
                        put(
                            JSONObject()
                                .put("queued", source.queued)
                                .put("wait_ms", source.waitMillis)
                                .put("elapsed_ms", source.elapsedMillis)
                                .put("throttled_titles", source.throttledTitles)
                                .put("effective_concurrency", source.effectiveConcurrency)
                                // KMK --> Older reports do not claim either completion state.
                                .put("power", source.power?.json() ?: JSONObject.NULL)
                                .put("completed", source.completed ?: JSONObject.NULL)
                                .put("remote_latency", source.remoteLatency?.json() ?: JSONObject.NULL)
                                .put("fetch_timing", source.fetchTiming?.json() ?: JSONObject.NULL)
                                .put("failure_reasons", JSONObject(source.failureReasons))
                                .put("remote_failure_details", JSONObject(source.remoteFailureDetails))
                                // KMK <--
                                .put(
                                    "phases",
                                    JSONObject().apply {
                                        source.phases.forEach { (phase, timing) ->
                                            put(phase, JSONObject().put("count", timing.count).put("worker_ms", timing.workerMillis))
                                        }
                                    },
                                ),
                        )
                    }
                },
            )
            .put(
                "source_deferrals",
                JSONArray().apply {
                    it.sourceDeferrals.forEach { source ->
                        put(JSONObject().put("queued", source.queued).put("reasons", JSONObject(source.reasons)))
                    }
                },
            )
        summary?.let { json.put("library_update", updateJson(it)) }
        json.put("historical_library_updates", JSONArray(updateHistory.map { updateJson(it) }))
        libraryProbe?.let {
            json.put(
                "library_read_probe",
                JSONObject()
                    .put("elapsed_ms", it.elapsedMs)
                    .put("titles", it.titles)
                    .put("chapters", it.chapters),
            )
        }
        memoryProbe?.let {
            json.put(
                "memory_snapshot",
                JSONObject()
                    .put("java_used_bytes", it.javaUsedBytes)
                    .put("native_allocated_bytes", it.nativeAllocatedBytes)
                    .put("pss_kb", it.pssKb),
            )
        }
        val automatic = JSONArray()
        val historical = JSONArray()
        for ((metric, bucket) in timings.toList() + history) {
            val samples = JSONArray()
            for (sample in bucket.samples) {
                samples.put(
                    JSONObject()
                        .put("elapsed_ms", sample.elapsedMs)
                        .put("outcome", sample.outcome)
                        .put("foreground_at_start", sample.foregroundAtStart)
                        .put("units", sample.units ?: JSONObject.NULL)
                        .put("java_used_bytes", sample.javaUsedBytes ?: JSONObject.NULL)
                        .put("native_allocated_bytes", sample.nativeAllocatedBytes ?: JSONObject.NULL)
                        .put("pss_kb", sample.pssKb ?: JSONObject.NULL)
                        .put("frame_count", sample.frameCount ?: JSONObject.NULL)
                        .put("deadline_count", sample.deadlineCount ?: JSONObject.NULL)
                        .put("missed_deadlines", sample.missedDeadlines ?: JSONObject.NULL)
                        .put("dropped_callbacks", sample.droppedCallbacks ?: JSONObject.NULL)
                        .put("frame_total_ns", sample.frameTotalNs ?: JSONObject.NULL)
                        .put("frame_max_ns", sample.frameMaxNs ?: JSONObject.NULL)
                        .put("data_path", sample.dataPath ?: JSONObject.NULL)
                        .put("battery_current_ua", sample.batteryCurrentUa ?: JSONObject.NULL)
                        .put("device_charge_delta_uah", sample.deviceChargeDeltaUah ?: JSONObject.NULL)
                        .put("device_energy_delta_nwh", sample.deviceEnergyDeltaNwh ?: JSONObject.NULL)
                        .put("process_cpu_delta_ms", sample.processCpuDeltaMs ?: JSONObject.NULL)
                        .put("gc_count_delta", sample.gcCountDelta ?: JSONObject.NULL)
                        .put("gc_time_delta_ms", sample.gcTimeDeltaMs ?: JSONObject.NULL)
                        .put("uid_rx_delta_bytes", sample.uidRxDeltaBytes ?: JSONObject.NULL)
                        .put("uid_tx_delta_bytes", sample.uidTxDeltaBytes ?: JSONObject.NULL)
                        .put("interval_ms", sample.intervalMs ?: JSONObject.NULL)
                        .put("reason_counts", sample.reasonCounts?.let { JSONObject(it) } ?: JSONObject.NULL)
                        .put("conditions_age_ms", sample.conditionsAgeMs ?: JSONObject.NULL)
                        .put(
                            "conditions",
                            sample.conditions?.json() ?: JSONObject.NULL,
                        ),
                )
            }
            (if (bucket.versionCode == BuildConfig.VERSION_CODE) automatic else historical).put(
                JSONObject()
                    .put("metric", metric.name)
                    .put("version_code", bucket.versionCode)
                    .put("total_count", bucket.count)
                    .put(
                        "recent_success_latency",
                        LibraryUpdateSummary.Latency.from(
                            bucket.samples.filter { it.outcome == "returned" || it.outcome == "success" }.map { it.elapsedMs },
                        )?.json() ?: JSONObject.NULL,
                    )
                    .put("max_sampled_heap_bytes", bucket.maxSampledHeapBytes ?: JSONObject.NULL)
                    .put("max_sampled_pss_kb", bucket.maxSampledPssKb ?: JSONObject.NULL)
                    .put("recent_samples", samples),
            )
        }
        json.put("automatic_timings", automatic)
        json.put("historical_timings", historical)
        json.put(
            "diagnostic_storage_cost_process",
            JSONObject()
                .put("writes", storageCost.writes)
                .put("total_ns", storageCost.totalNs)
                .put("max_ns", storageCost.maxNs)
                .put("main_writes", storageCost.mainWrites)
                .put("main_total_ns", storageCost.mainTotalNs)
                .put("dropped_samples", storageCost.droppedSamples),
        )
        json.put("metrics_without_samples", JSONArray(TakimiTimings.Metric.entries.filterNot { it in timings || it == TakimiTimings.Metric.LIBRARY_FILTER_SEARCH }.map { it.name }))
        val checks = JSONArray()
        for (check in Check.entries) {
            val result = observations[check.name] ?: continue
            checks.put(
                JSONObject()
                    .put("check", check.name)
                    .put("result", result)
                    .put("manual_elapsed_ms", JSONObject.NULL),
            )
        }
        json.put("manual_checks", checks)
        return json.toString(2)
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val view = LocalView.current
        val diagnosticApp = context.applicationContext as? eu.kanade.tachiyomi.App
        val scope = rememberCoroutineScope()
        val store = remember { Injekt.get<PreferenceStore>() }
        val consentPreference = remember { LibraryUpdateSummary.consentPreference(store) }
        val consent by consentPreference.collectPreference()
        val summaryPreference = remember { LibraryUpdateSummary.preference(store) }
        val summaryRaw by summaryPreference.collectPreference()
        val sourceManager = remember { Injekt.get<tachiyomi.domain.source.service.SourceManager>() }
        val enabled = consent.isNotEmpty()
        val sameSession = sessionConsent == consent
        // KMK --> Decode the current run and its comparison together off the UI thread.
        var lastReport by remember(consent, summaryRaw) { mutableStateOf<LibraryUpdateSummary?>(null) }
        val summary = lastReport
        var comparisons by remember(consent, summaryRaw) { mutableStateOf(emptyList<LibraryUpdateSummary>()) }
        var localSourceIds by remember(consent, summaryRaw) { mutableStateOf(emptyList<Long>()) }
        // KMK <--
        var timings by remember { mutableStateOf<Map<TakimiTimings.Metric, TakimiTimings.Bucket>>(emptyMap()) }
        var history by remember { mutableStateOf<List<Pair<TakimiTimings.Metric, TakimiTimings.Bucket>>>(emptyList()) }
        var refreshing by remember(consent, summaryRaw) { mutableStateOf(false) }
        var refreshError by remember(consent) { mutableStateOf(false) }
        var loaded by remember(consent, summaryRaw) { mutableStateOf(false) }
        var showDetails by remember { mutableStateOf(false) }
        var writingCheck by remember(consent) { mutableStateOf<Check?>(null) }
        var writeError by remember(consent) { mutableStateOf<Check?>(null) }
        var probeMessage by remember(consent) { mutableStateOf("") }
        var busy by remember(consent) { mutableStateOf(false) }

        suspend fun refreshMeasurements() {
            if (refreshing || consent.isEmpty() || consentPreference.get() != consent) return
            refreshing = true
            refreshError = false
            try {
                diagnosticApp?.refreshDiagnosticFrames()
                val snapshot = withIOContext {
                    TakimiTimings.flushPending()
                    TakimiTimings.exportSnapshot(store, consent)
                }
                if (snapshot != null && consentPreference.get() == consent) {
                    timings = snapshot.current
                    history = snapshot.history
                    // KMK -->
                    if (summaryPreference.get() == summaryRaw) {
                        lastReport = snapshot.lastUpdate
                        comparisons = snapshot.lastUpdate?.takeIf { it.versionCode == BuildConfig.VERSION_CODE }
                            ?.manualRuns(snapshot.updateHistory).orEmpty()
                        localSourceIds = LibraryUpdateSummary.localSourceIds(consent, summaryRaw)
                    }
                    // KMK <--
                    loaded = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                refreshError = true
            } finally {
                refreshing = false
            }
        }

        LaunchedEffect(consent, summaryRaw) {
            if (sessionConsent != consent) resetSession(store, consent)
            if (enabled) refreshMeasurements()
        }
        var message by remember { mutableStateOf("") }
        var preview by remember { mutableStateOf<Pair<String, String>?>(null) }
        var stagedExport by remember { mutableStateOf<Pair<String, String>?>(null) }
        var preparingReport by remember { mutableStateOf(false) }
        var savingReport by remember { mutableStateOf(false) }
        var confirmClear by remember(consent) { mutableStateOf(false) }
        // KMK -->
        var changingConsent by remember { mutableStateOf(false) }
        var consentError by remember { mutableStateOf(false) }
        fun changeDiagnostics(clearOnly: Boolean) {
            if (changingConsent || consentPreference.get() != consent) return
            val enable = !enabled
            changingConsent = true
            consentError = false
            scope.launch {
                try {
                    val saved = withContext(Dispatchers.IO + NonCancellable) {
                        if (clearOnly) LibraryUpdateSummary.clear(store) else LibraryUpdateSummary.setEnabled(store, enable)
                    }
                    diagnosticApp?.refreshDiagnosticFrames()
                    consentError = !saved
                    preview = null
                    stagedExport = null
                    message = if (saved && clearOnly) "Локальные результаты очищены" else ""
                } finally {
                    changingConsent = false
                }
            }
        }
        // KMK <--
        val export = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            val payload = stagedExport
            stagedExport = null
            if (uri == null && payload != null) message = "Сохранение JSON отменено"
            if (uri != null && payload != null && consentPreference.get() == payload.first) {
                savingReport = true
                scope.launch {
                    try {
                        message = withIOContext {
                            // KMK -->
                            val saved = writeDiagnosticDocument(context.contentResolver, uri, payload.second.toByteArray(Charsets.UTF_8)) {
                                consentPreference.get() == payload.first
                            }
                            if (!saved) return@withIOContext "Экспорт отменён"
                            // KMK <--
                            "Диагностика JSON сохранена"
                        }
                        context.toast(message)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        message = "Не удалось сохранить отчёт"
                        context.toast(message)
                    } finally {
                        savingReport = false
                    }
                }
            }
        }

        // KMK --> Wait for the optional cards to settle before jumping. A result never starts a probe.
        val listState = rememberLazyListState()
        var jump by remember {
            mutableStateOf(SearchableSettings.pendingSearchTarget?.takeIf { it.routeKey == key })
        }
        LaunchedEffect(jump, enabled, sameSession, loaded, refreshError) {
            val target = jump ?: return@LaunchedEffect
            if (SearchableSettings.pendingSearchTarget === target) SearchableSettings.pendingSearchTarget = null
            if (enabled && (!sameSession || (!loaded && !refreshError))) return@LaunchedEffect
            if (enabled) {
                val section = DiagnosticSection.entries.firstOrNull { it.name == target.group } ?: return@LaunchedEffect
                listState.scrollToItem(section.slot(comparisons.size == 2, history.isNotEmpty(), Check.entries.size))
            }
            jump = null
        }
        // KMK <--
        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(KMR.strings.takimi_diagnostics_entry),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { padding ->
            LazyColumn(
                // KMK -->
                state = listState,
                // KMK <--
                contentPadding = padding,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            if (enabled) {
                                stringResource(KMR.strings.takimi_diagnostics_enabled, BuildConfig.VERSION_CODE)
                            } else {
                                stringResource(KMR.strings.takimi_diagnostics_disabled)
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(stringResource(KMR.strings.takimi_diagnostics_retention), style = MaterialTheme.typography.bodyMedium)
                        // KMK -->
                        Button(enabled = !changingConsent, onClick = { changeDiagnostics(clearOnly = false) }) {
                            Text(stringResource(if (enabled) KMR.strings.takimi_diagnostics_disable else KMR.strings.takimi_diagnostics_enable))
                        }
                        if (consentError) {
                            Text(stringResource(KMR.strings.takimi_diagnostics_consent_error), color = MaterialTheme.colorScheme.error)
                        }
                        // KMK <--
                    }
                }
                if (enabled && sameSession && !changingConsent) {
                    item {
                        DiagnosticCard(stringResource(KMR.strings.takimi_diagnostics_export)) {
                            Text(stringResource(KMR.strings.takimi_diagnostics_export_hint))
                            Button(enabled = !preparingReport && !savingReport && stagedExport == null, onClick = {
                                preparingReport = true
                                scope.launch {
                                    try {
                                        diagnosticApp?.refreshDiagnosticFrames()
                                        val snapshot = withIOContext {
                                            TakimiTimings.flushPending()
                                            TakimiTimings.exportSnapshot(store, consent)
                                        }
                                            ?: return@launch
                                        if (consentPreference.get() == consent && sessionConsent == consent) {
                                            history = snapshot.history
                                            timings = snapshot.current
                                            val localManual = manual
                                            val display = view.display
                                            val payload = withIOContext {
                                                report(
                                                    snapshot.lastUpdate,
                                                    snapshot.current,
                                                    snapshot.history,
                                                    snapshot.updateHistory,
                                                    snapshot.storageCost,
                                                    localManual.libraryProbe,
                                                    localManual.memoryProbe,
                                                    localManual.observations,
                                                    LibraryDiagnosticEvidence.collect(context),
                                                    displaySnapshot(display),
                                                )
                                            }
                                            if (consentPreference.get() == consent && sessionConsent == consent) preview = consent to payload
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        message = "Не удалось подготовить отчёт"
                                    } finally {
                                        preparingReport = false
                                    }
                                }
                            }) { Text(stringResource(if (preparingReport) KMR.strings.takimi_diagnostics_generating else KMR.strings.takimi_diagnostics_preview)) }
                            if (message.isNotEmpty()) Text(message)
                        }
                    }
                    // KMK -->
                    val manualRuns = comparisons
                    if (manualRuns.size == 2) {
                        item {
                            DiagnosticCard(stringResource(KMR.strings.takimi_manual_runs)) {
                                ManualRun(manualRuns.first(), stringResource(KMR.strings.takimi_run_latest))
                                ManualRun(manualRuns.last(), stringResource(KMR.strings.takimi_run_previous))
                                Text(
                                    stringResource(KMR.strings.takimi_run_conditions),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    // KMK <--
                    item {
                        DiagnosticCard(stringResource(KMR.strings.takimi_update_log_title)) {
                            // KMK -->
                            if (summary == null && summaryRaw.isNotEmpty()) {
                                if (refreshError || (loaded && !refreshing)) {
                                    Text(stringResource(KMR.strings.takimi_run_unavailable))
                                } else {
                                    LinearProgressIndicator(Modifier.fillMaxWidth())
                                }
                                return@DiagnosticCard
                            }
                            // KMK <--
                            Text(
                                when {
                                    summary == null -> stringResource(KMR.strings.takimi_update_empty)
                                    summary.versionCode != BuildConfig.VERSION_CODE -> stringResource(KMR.strings.takimi_update_old_result)
                                    else -> stringResource(KMR.strings.takimi_update_recorded)
                                },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (summary == null) {
                                Text("Запусти обычное обновление библиотеки.")
                            } else {
                                // KMK -->
                                UpdateSummaryOverview(summary)
                                if (summary.foregroundRequestAccepted == false) {
                                    Text(stringResource(KMR.strings.takimi_update_foreground_failed), color = MaterialTheme.colorScheme.error)
                                }
                                summary.power?.let { power ->
                                    if (power.windows.nonInteractive.elapsedMillis >= 1000) {
                                        Text(
                                            stringResource(
                                                KMR.strings.takimi_update_power_time,
                                                power.windows.nonInteractive.elapsedMillis / 1000,
                                                power.deepSleepMillis / 1000,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                                summary.fetchDetails?.let { details ->
                                    Text(stringResource(if (details) KMR.strings.takimi_update_mode_full else KMR.strings.takimi_update_mode_chapters))
                                }
                                summary.tail?.let { tail ->
                                    Text(stringResource(KMR.strings.takimi_tail_start, tail.reachedAtMillis / 1000))
                                    Text(
                                        tail.durationMillis?.let { stringResource(KMR.strings.takimi_tail_duration, it / 1000) }
                                            ?: stringResource(KMR.strings.takimi_tail_partial),
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Text(stringResource(KMR.strings.takimi_tail_sources, tail.remaining, tail.sources, tail.largestQueue))
                                }
                                TextButton(onClick = { navigator.push(SettingsTakimiLibraryScreen) }) {
                                    Text(stringResource(KMR.strings.takimi_update_settings))
                                }
                                // KMK <--
                                val seconds = summary.elapsedMillis / 1000
                                Text(
                                    stringResource(
                                        KMR.strings.takimi_update_duration,
                                        seconds / 60,
                                        seconds % 60,
                                        summary.newChapters,
                                        summary.newTitles,
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            summary?.queueSelectionText()?.let { Text(it) }
                            Text("Время фазы обновления глав, не полное время работы фоновой задачи.")
                            summary?.let {
                                Text("Источников: ${it.sourceCount ?: "—"} · параллельность: ${it.concurrentSources ?: "—"} × ${it.perSourceConcurrency ?: "—"}")
                                if (it.versionCode != BuildConfig.VERSION_CODE) {
                                    Text("Версия последнего замера: ${it.versionCode ?: "не записана"}. Для сравнения запусти обновление на текущей версии.")
                                }
                                // KMK -->
                                val failureLabels = mapOf(
                                    "authentication" to stringResource(KMR.strings.takimi_login_signals),
                                    "url_changed" to stringResource(KMR.strings.takimi_failure_url_changed),
                                    "dns" to stringResource(KMR.strings.takimi_failure_dns),
                                    "tls" to stringResource(KMR.strings.takimi_failure_tls),
                                    "connection" to stringResource(KMR.strings.takimi_failure_connection),
                                    "parse" to stringResource(KMR.strings.takimi_failure_parse),
                                    "missing_element" to stringResource(KMR.strings.takimi_failure_missing_element),
                                    "invalid_argument" to stringResource(KMR.strings.takimi_failure_invalid_argument),
                                    "invalid_state" to stringResource(KMR.strings.takimi_failure_invalid_state),
                                )
                                val fetchLabels = mapOf(
                                    "fetch.title_deadline" to stringResource(KMR.strings.takimi_fetch_deadline),
                                    "deadline.unobserved" to stringResource(KMR.strings.takimi_deadline_unobserved),
                                    "deadline.started" to stringResource(KMR.strings.takimi_deadline_started),
                                    "deadline.dns" to stringResource(KMR.strings.takimi_deadline_dns),
                                    "deadline.connect" to stringResource(KMR.strings.takimi_deadline_connect),
                                    "deadline.request" to stringResource(KMR.strings.takimi_deadline_request),
                                    "deadline.response" to stringResource(KMR.strings.takimi_deadline_response),
                                    "deadline.complete" to stringResource(KMR.strings.takimi_deadline_complete),
                                    "deadline.failed" to stringResource(KMR.strings.takimi_deadline_failed),
                                    "fetch.socket_timeout" to stringResource(KMR.strings.takimi_fetch_socket_timeout),
                                    "fetch.legacy_api" to stringResource(KMR.strings.takimi_fetch_legacy_api),
                                    "fetch.licensed_empty" to stringResource(KMR.strings.takimi_fetch_licensed),
                                    "fetch.http_404_login_hint" to stringResource(KMR.strings.takimi_login_hint_404),
                                )
                                // KMK <--
                                if (it.sourceTimings.isNotEmpty()) {
                                    Text("Время по источникам (от медленных к быстрым)", style = MaterialTheme.typography.titleSmall)
                                    val longest = it.sourceTimings.maxOf { source -> source.elapsedMillis }.coerceAtLeast(1L)
                                    // KMK --> Avoid composing dozens of detailed phase lists on opening the report.
                                    var allSources by remember(summaryRaw) { mutableStateOf(false) }
                                    val visibleSources = if (allSources) it.sourceTimings else it.sourceTimings.take(3)
                                    if (it.sourceTimings.size > 3) {
                                        TextButton(onClick = { allSources = !allSources }) {
                                            Text(
                                                if (allSources) {
                                                    stringResource(KMR.strings.takimi_update_fewer_sources)
                                                } else {
                                                    stringResource(KMR.strings.takimi_update_more_sources, it.sourceTimings.size - 3)
                                                },
                                            )
                                        }
                                    }
                                    // KMK <--
                                    visibleSources.forEachIndexed { index, source ->
                                        val name = localSourceIds.getOrNull(index)?.let { id ->
                                            updateSourceName(id, sourceManager)
                                        } ?: "Источник ${index + 1}"
                                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(
                                                "$name · ${source.elapsedMillis / 1000} с",
                                                style = MaterialTheme.typography.titleSmall,
                                            )
                                            // KMK --> Partial timings remain useful without looking like full runs.
                                            source.completed?.let { completed ->
                                                Text(
                                                    stringResource(
                                                        if (completed) KMR.strings.takimi_update_completed else KMR.strings.takimi_update_source_unfinished,
                                                    ),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            // KMK <--
                                            LinearProgressIndicator(
                                                progress = { (source.elapsedMillis.toDouble() / longest).toFloat().coerceIn(0f, 1f) },
                                                modifier = Modifier.fillMaxWidth().height(6.dp),
                                            )
                                            Text(
                                                "${source.queued} тайтлов · ожидание старта ${source.waitMillis / 1000} с · до ${source.effectiveConcurrency} потоков · ограничено ${source.throttledTitles}",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                            // KMK -->
                                            source.power?.let { split ->
                                                if (split.interactive.elapsedMillis >= 15_000 && split.nonInteractive.elapsedMillis >= 15_000) {
                                                    Text(
                                                        stringResource(
                                                            KMR.strings.takimi_update_power_rate,
                                                            split.interactive.successesPerMinute ?: 0.0,
                                                            split.nonInteractive.successesPerMinute ?: 0.0,
                                                        ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                    )
                                                }
                                            }
                                            if (source.failureReasons.isNotEmpty()) {
                                                Text(
                                                    it.failureReasonText(failureLabels, source.failureReasons),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                            val details = source.remoteFailureDetails.filterKeys { code -> code in fetchLabels }
                                            if (details.isNotEmpty()) {
                                                Text(stringResource(KMR.strings.takimi_fetch_breakdown), style = MaterialTheme.typography.labelMedium)
                                                Text(
                                                    it.failureReasonText(fetchLabels, details),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                            // KMK <--
                                            // KMK -->
                                            source.fetchTiming?.let { times ->
                                                if (times.withSleep > 0 || times.lateWhileAwake > 0 || times.deadlines > 0 || times.slowCancellations > 0) {
                                                    Text(
                                                        stringResource(
                                                            KMR.strings.takimi_fetch_timing,
                                                            times.withSleep,
                                                            times.deadlines,
                                                            times.lateWhileAwake,
                                                            times.maxCancellationMs,
                                                        ),
                                                        style = MaterialTheme.typography.bodySmall,
                                                    )
                                                }
                                            }
                                            // KMK <--
                                            source.remoteLatency?.let { remote ->
                                                Text(
                                                    stringResource(KMR.strings.takimi_request_latency, remote.samples, remote.p50, remote.p95, remote.p99),
                                                    style = MaterialTheme.typography.bodySmall,
                                                )
                                            }
                                            val phaseLabels = mapOf(
                                                "remote_fetch_failed" to stringResource(KMR.strings.takimi_phase_remote_failed),
                                                "remote_metadata_failed" to stringResource(KMR.strings.takimi_phase_metadata_failed),
                                                "remote_chapters_failed" to stringResource(KMR.strings.takimi_phase_chapters_failed),
                                                "chapter_snapshot_failed" to stringResource(KMR.strings.takimi_phase_snapshot_failed),
                                                "local_apply_failed" to stringResource(KMR.strings.takimi_phase_apply_failed),
                                                "limiter_wait" to "Ожидание разрешения",
                                                "chapter_snapshot" to "Чтение глав из БД",
                                                "remote_fetch" to "Запрос расширения",
                                                "remote_metadata" to "Метаданные",
                                                "remote_metadata_404" to "Метаданные · из них HTTP 404",
                                                "remote_metadata_cancelled" to "Метаданные · из них отменено",
                                                "remote_chapters" to "Список глав",
                                                "remote_chapters_404" to "Главы · из них HTTP 404",
                                                "remote_chapters_cancelled" to "Главы · из них отменено",
                                                "local_apply" to "Локальная обработка",
                                                "title_refresh" to "Обновление тайтла целиком",
                                                // KMK -->
                                                "adaptive_refresh" to stringResource(KMR.strings.takimi_phase_extra_worker),
                                                // KMK <--
                                            )
                                            phaseLabels.forEach { (code, label) ->
                                                source.phases[code]?.takeIf { it.count > 0L }?.let { timing ->
                                                    val duration = if (timing.workerMillis < 1000) "${timing.workerMillis} мс" else "${timing.workerMillis / 1000} с"
                                                    Text(
                                                        "$label: $duration суммарно · ${timing.workerMillis / timing.count} мс в среднем · ${timing.count} замеров",
                                                        style = MaterialTheme.typography.bodySmall,
                                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    )
                                                }
                                            }
                                            if ("remote_fetch" in source.phases && "remote_metadata" !in source.phases && "remote_chapters" !in source.phases) {
                                                Text(
                                                    "В этом замере есть только общее время запроса расширения. Отдельное время глав и метаданных неизвестно.",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                    Text(
                                        "Полосы показывают относительную длительность. Фазы — время работы потоков, не доли общего времени; при параллельной работе они перекрываются.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (it.failed > 0) {
                                    Text("Причины ошибок", style = MaterialTheme.typography.titleSmall)
                                    Text(
                                        it.failureReasonText(
                                            failureLabels,
                                        ),
                                    )
                                }
                                if (it.authenticationReasons.isNotEmpty()) {
                                    Text(stringResource(KMR.strings.takimi_login_signals), style = MaterialTheme.typography.titleSmall)
                                    it.authenticationReasons.entries.sortedByDescending { entry -> entry.value }.forEach { (reason, count) ->
                                        val label = when (reason) {
                                            "http_401" -> "HTTP 401: требуется вход"
                                            "http_403" -> "HTTP 403 с требованием входа"
                                            "http_404" -> stringResource(KMR.strings.takimi_login_hint_404)
                                            else -> "Сообщение расширения о входе"
                                        }
                                        Text("$label: $count")
                                    }
                                }
                                if (it.deferred > 0) {
                                    Text("Почему отложено", style = MaterialTheme.typography.titleSmall)
                                    Text(it.deferredReasonText())
                                    if (it.sourceDeferrals.isNotEmpty()) {
                                        Text("По источникам (без названий)", style = MaterialTheme.typography.titleSmall)
                                        it.sourceDeferrals.forEachIndexed { index, source ->
                                            Text("Источник ${index + 1}: ${source.reasons.values.sum()} из ${source.queued} отложено")
                                        }
                                    }
                                }
                            }
                        }
                    }
                    item {
                        DiagnosticCard(stringResource(KMR.strings.takimi_diagnostics_automatic)) {
                            Text("Пользуйся приложением как обычно. Время измеряется по завершению операций, без ручного таймера. Подготовка кадра не равна фактической отрисовке; первый декодированный кадр может быть предзагруженным.")
                            Text("Фоновый интервал — время между событиями жизненного цикла процесса, а не время запуска. Замеры очередей включают ожидания внутри задачи, но не ожидание её запуска системой.")
                            val activeMetrics = Metric.entries.filterNot { it == Metric.LIBRARY_FILTER_SEARCH }
                            val collected = activeMetrics.count { timings[it]?.samples?.isNotEmpty() == true }
                            Text(
                                if (loaded) "Записано типов замеров: $collected из ${activeMetrics.size}" else "Показания ещё не загружены",
                                style = MaterialTheme.typography.titleMedium,
                            )
                            Text("Ручные отметки не запускают сбор данных. Показаны локально прочитанные замеры текущей версии, а не подтверждение записи файла отчёта. Для новых данных обнови показания.")
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(enabled = !refreshing, onClick = {
                                    scope.launch { refreshMeasurements() }
                                }) { Text(if (refreshing) "Читаем…" else "Обновить") }
                                TextButton(onClick = { showDetails = !showDetails }) {
                                    Text(if (showDetails) "Скрыть детали" else "Все метрики")
                                }
                            }
                            if (refreshError) Text("Не удалось прочитать замеры. Повтори обновление.", color = MaterialTheme.colorScheme.error)
                            if (showDetails) {
                                if (timings.isEmpty()) Text("Замеров ещё нет. Открой библиотеку, статистику, главу или перезапусти приложение.")
                                for ((metric, bucket) in timings) {
                                    val returned = bucket.samples.filter { it.outcome == "returned" }.map { it.elapsedMs }.sorted()
                                    val median = if (returned.isEmpty()) {
                                        null
                                    } else {
                                        (
                                            returned[(returned.size - 1) / 2] / 2.0 + returned[returned.size / 2] / 2.0
                                            )
                                    }
                                    Text(metric.label, style = MaterialTheme.typography.titleSmall)
                                    val frameCount = bucket.samples.sumOf { it.frameCount ?: 0 }
                                    val deadlines = bucket.samples.sumOf { it.deadlineCount ?: 0 }
                                    val missed = bucket.samples.sumOf { it.missedDeadlines ?: 0 }
                                    if (frameCount > 0) {
                                        val dropped = bucket.samples.sumOf { it.droppedCallbacks ?: 0 }
                                        val avg = bucket.samples.sumOf { it.frameTotalNs ?: 0L } / frameCount / 1_000_000.0
                                        Text("Кадров в последних ${bucket.samples.size} окнах (всего окон: ${bucket.count}): $frameCount · среднее: ${"%.1f".format(avg)} мс · нарушено дедлайнов: $missed из $deadlines · потеряно событий: $dropped")
                                    } else if (bucket.maxSampledPssKb != null) {
                                        Text("Снимков: ${bucket.count} · максимум PSS: ${bucket.maxSampledPssKb / 1024} МиБ")
                                    } else {
                                        Text("Всего: ${bucket.count} · в выборке: ${bucket.samples.size} · медиана завершённых: ${median?.let { "$it мс" } ?: "—"}")
                                    }
                                    val last = bucket.samples.lastOrNull()
                                    if (last != null) {
                                        Text("Последний: ${last.elapsedMs} мс · ${outcomeLabel(last.outcome)}")
                                    }
                                }
                                val missing = TakimiTimings.Metric.entries.filterNot { it in timings || it == TakimiTimings.Metric.LIBRARY_FILTER_SEARCH }
                                if (missing.isNotEmpty()) {
                                    Text("Без замеров: ${missing.size}", style = MaterialTheme.typography.titleSmall)
                                    Text(missing.joinToString("\n") { it.label }, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            Text("Условия: тип сети, зарядка, энергосбережение, температура батареи и системный тепловой статус. Это периодический снимок, а не точное состояние в течение всей операции. Отчёт включает стоимость записи диагностики и число потерянных образцов в текущем процессе. Запись выполняется в фоне; при принудительном завершении процесса последние ожидающие образцы могут не сохраниться.")
                            Text("Ток и изменение заряда/энергии относятся ко всему устройству, не только TakimiSU. CPU — время процесса, трафик — счётчики UID. Недоступные значения не заменяются нулями.")
                            Text("Java/native и PSS измеряются периодически; максимумы — только среди снимков, не абсолютный пик. Кадры: последние окна наблюдения, не FPS дисплея. Первый кадр новой разметки исключён.")
                        }
                    }
                    if (history.isNotEmpty()) {
                        item {
                            DiagnosticCard("История версий") {
                                Text("Сравнивай одинаковые операции и условия. Выборки могут различаться; проценты ускорения автоматически не рассчитываются.")
                                val versions = history.groupBy { it.second.versionCode }.toSortedMap(compareByDescending { it })
                                for ((version, entries) in versions) {
                                    Text("Build $version · ${entries.size} показателей", style = MaterialTheme.typography.titleSmall)
                                    for ((metric, old) in entries) {
                                        val current = timings[metric] ?: continue
                                        fun median(bucket: TakimiTimings.Bucket): Double? {
                                            val values = bucket.samples.filter { it.outcome == "returned" }.map { it.elapsedMs }.sorted()
                                            if (values.isEmpty()) return null
                                            return values[(values.size - 1) / 2] / 2.0 + values[values.size / 2] / 2.0
                                        }
                                        val before = median(old) ?: continue
                                        val after = median(current) ?: continue
                                        Text("${metric.label}: $before → $after мс (завершившиеся: ${old.samples.count { it.outcome == "returned" }} / ${current.samples.count { it.outcome == "returned" }})")
                                    }
                                }
                            }
                        }
                    }
                    item {
                        DiagnosticCard(stringResource(KMR.strings.takimi_diagnostics_performance)) {
                            Text("Один локальный запрос библиотеки и снимок памяти. Без сети и изменения данных.")
                            Button(
                                enabled = !busy && writingCheck == null,
                                onClick = {
                                    val token = consent
                                    busy = true
                                    probeMessage = "Чтение библиотеки: выполняется"
                                    scope.launch {
                                        try {
                                            val result = withIOContext {
                                                val start = SystemClock.elapsedRealtime()
                                                val manga = Injekt.get<GetLibraryManga>().await().distinctBy { it.id }
                                                LibraryProbe(
                                                    SystemClock.elapsedRealtime() - start,
                                                    manga.size,
                                                    manga.sumOf { it.totalChapters },
                                                )
                                            }
                                            if (consentPreference.get() == token && sessionConsent == token) {
                                                probeMessage = if (updateManual(store, token) { it.copy(libraryProbe = result) }) {
                                                    "Чтение библиотеки: результат сохранён"
                                                } else {
                                                    "Чтение библиотеки: результат не сохранён"
                                                }
                                            }
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            probeMessage = "Чтение библиотеки: ошибка, новый результат не записан"
                                        } finally {
                                            busy = false
                                        }
                                    }
                                },
                            ) { Text(if (busy) "Измеряем…" else "Измерить чтение библиотеки") }
                            val library = manual.libraryProbe
                            Text(if (library == null) "Чтение библиотеки: нет сохранённого замера" else "Последний сохранённый: ${library.titles} тайтлов · ${library.chapters} глав · ${library.elapsedMs} мс")
                            OutlinedButton(enabled = !busy && writingCheck == null, onClick = {
                                val token = consent
                                busy = true
                                probeMessage = "Снимок памяти: выполняется"
                                scope.launch {
                                    try {
                                        val result = withIOContext {
                                            val runtime = Runtime.getRuntime()
                                            MemoryProbe(
                                                runtime.totalMemory() - runtime.freeMemory(),
                                                Debug.getNativeHeapAllocatedSize(),
                                                Debug.getPss().toInt(),
                                            )
                                        }
                                        probeMessage = if (updateManual(store, token) { it.copy(memoryProbe = result) }) {
                                            "Снимок памяти: результат сохранён"
                                        } else {
                                            "Снимок памяти: результат не сохранён"
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        probeMessage = "Снимок памяти: ошибка, новый результат не записан"
                                    } finally {
                                        busy = false
                                    }
                                }
                            }) { Text("Снимок памяти") }
                            val memory = manual.memoryProbe
                            Text(if (memory == null) "Память: нет сохранённого снимка" else "Последний сохранённый: Java ${memory.javaUsedBytes / 1_048_576} МиБ · native ${memory.nativeAllocatedBytes / 1_048_576} МиБ · PSS ${memory.pssKb / 1024} МиБ")
                            if (probeMessage.isNotEmpty()) Text(probeMessage, style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    item {
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            Text(stringResource(KMR.strings.takimi_diagnostics_checks), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                            val marked = Check.entries.count { manual.observations[it.name] in setOf("pass", "fail", "skip") }
                            Text("Отмечено: $marked из ${Check.entries.size}. Отметка оценивает работу, но не заменяет автоматический замер.")
                            Text("Ниже отдельно показаны сохранённая отметка и данные, обнаруженные при последнем обновлении показаний.")
                        }
                    }
                    items(Check.entries, key = { it.name }) { check ->
                        DiagnosticCard(check.label) {
                            Text(check.instructions)
                            val selected = manual.observations[check.name]
                            Text(
                                when {
                                    writingCheck == check -> "Сохраняем отметку…"
                                    writeError == check -> "Новая отметка не сохранена"
                                    selected in setOf("pass", "fail", "skip") -> "Отметка сохранена: ${observationLabel(selected)}"
                                    else -> "Ручная проверка: не отмечена"
                                },
                                style = MaterialTheme.typography.titleSmall,
                                color = if (writeError == check || selected == "fail") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                for ((result, label) in listOf("pass" to "Работает", "fail" to "Ошибка", "skip" to "Пропуск")) {
                                    FilterChip(
                                        selected = selected == result,
                                        enabled = writingCheck == null && !busy,
                                        onClick = {
                                            writingCheck = check
                                            writeError = null
                                            val token = consent
                                            scope.launch {
                                                try {
                                                    if (!updateManual(store, token) { it.copy(observations = it.observations + (check.name to result)) }) {
                                                        writeError = check
                                                    }
                                                    refreshMeasurements()
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    writeError = check
                                                } finally {
                                                    writingCheck = null
                                                }
                                            }
                                        },
                                        label = { Text(label) },
                                    )
                                }
                            }
                            val related = metricsFor(check)
                            val present = related.count { timings[it]?.samples?.isNotEmpty() == true }
                            Text(
                                when {
                                    related.isEmpty() -> "Отдельный автоматический замер не предусмотрен"
                                    !loaded -> "Автоматические замеры: показания ещё не загружены"
                                    present == 0 -> "Автоматические замеры: пока нет записей"
                                    else -> "Автоматические замеры: $present из ${related.size} типов записано"
                                },
                                style = MaterialTheme.typography.titleSmall,
                            )
                            if (loaded) {
                                for (metric in related) {
                                    val bucket = timings[metric]
                                    val last = bucket?.samples?.lastOrNull()
                                    Text(
                                        if (last == null) "${metric.label}: нет замера" else "${metric.label}: ${bucket?.count ?: 0} записей · ${outcomeLabel(last.outcome)} · ${last.elapsedMs} мс",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (last == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                    )
                                }
                            }
                            if (check == Check.SCHEDULE) Text("Фоновый запуск не доказывает, что расписание и отмена работают правильно.", style = MaterialTheme.typography.bodySmall)
                            if (check == Check.BACKUP) Text("Записанная ошибка — это замер ошибки, а не успешный бэкап. Восстановление проверяй отдельно.", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item {
                        DiagnosticCard(stringResource(KMR.strings.takimi_diagnostics_clear)) {
                            OutlinedButton(
                                enabled = !preparingReport && !savingReport && stagedExport == null && !busy && writingCheck == null,
                                onClick = { confirmClear = true },
                            ) { Text("Очистить все результаты") }
                        }
                    }
                }
            }
        }
        if (confirmClear && enabled) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Очистить результаты диагностики?") },
                text = { Text("Все локальные замеры, история версий и ручные отметки будут удалены. Библиотека, история чтения и настройки не изменятся. Уже сохранённые JSON-файлы останутся.") },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) { Text("Отмена") }
                },
                confirmButton = {
                    TextButton(
                        enabled = !preparingReport && !savingReport && stagedExport == null && !busy && writingCheck == null,
                        onClick = {
                            confirmClear = false
                            // KMK -->
                            changeDiagnostics(clearOnly = true)
                            // KMK <--
                        },
                    ) { Text("Очистить") }
                },
            )
        }
        preview?.takeIf { enabled && it.first == consent }?.let { payload ->
            AlertDialog(
                onDismissRequest = { preview = null },
                title = { Text("Обезличенный отчёт") },
                text = {
                    val lines = remember(payload.second) { payload.second.lines() }
                    LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                        items(lines.size) { index ->
                            Text(lines[index], style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        if (consentPreference.get() == payload.first) {
                            stagedExport = payload
                            preview = null
                            try {
                                export.launch("takimisu-diagnostics.json")
                            } catch (_: Exception) {
                                stagedExport = null
                                message = "Не удалось открыть сохранение файла"
                            }
                        }
                    }) { Text("Сохранить JSON") }
                },
                dismissButton = {
                    TextButton(onClick = {
                        if (consentPreference.get() == payload.first) {
                            if (payload.second.length > MAX_CLIPBOARD_CHARS) {
                                message = "Отчёт слишком большой для буфера обмена. Сохраните JSON."
                            } else {
                                message = try {
                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                    clipboard.setPrimaryClip(ClipData.newPlainText("TakimiSU diagnostics", payload.second))
                                    "Отчёт скопирован"
                                } catch (_: Exception) {
                                    "Не удалось скопировать отчёт. Сохраните JSON."
                                }
                            }
                            preview = null
                        }
                    }) { Text("Копировать") }
                },
            )
        }
    }

    // KMK -->
    @Composable
    private fun ManualRun(run: LibraryUpdateSummary, label: String) {
        val mode = when (run.adaptiveSourceConcurrency) {
            true -> stringResource(KMR.strings.takimi_source_adaptive)
            false -> stringResource(KMR.strings.takimi_run_fixed, run.perSourceConcurrency?.toString() ?: "—")
            null -> "—"
        }
        val details = when (run.fetchDetails) {
            true -> stringResource(KMR.strings.takimi_update_mode_full)
            false -> stringResource(KMR.strings.takimi_update_mode_chapters)
            null -> "—"
        }
        val seconds = run.elapsedMillis / 1000
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(KMR.strings.takimi_run_time, label, seconds / 60, seconds % 60),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            Text("$mode · $details", style = MaterialTheme.typography.bodyMedium)
            run.tail?.durationMillis?.let {
                Text(stringResource(KMR.strings.takimi_tail_duration, it / 1000))
            }
            Text(
                stringResource(KMR.strings.takimi_run_counts, run.queued, run.attempted ?: 0, run.failed, run.deferred, run.skipped),
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    // KMK <--

    @Composable
    private fun UpdateSummaryOverview(summary: LibraryUpdateSummary) {
        val accounted = summary.queued - summary.unfinished
        val fraction = if (summary.queued > 0) {
            (accounted.toDouble() / summary.queued).toFloat().coerceIn(0f, 1f)
        } else {
            0f
        }
        val status = when (summary.status) {
            "cancelled" -> KMR.strings.takimi_update_cancelled
            "completed" -> if (summary.failed + summary.deferred + summary.unfinished > 0) {
                KMR.strings.takimi_update_partial
            } else {
                KMR.strings.takimi_update_completed
            }
            else -> KMR.strings.takimi_update_failed
        }
        Text(stringResource(status), style = MaterialTheme.typography.titleMedium)
        Text(
            text = "$accounted / ${summary.queued}",
            style = MaterialTheme.typography.headlineMedium,
        )
        Text(
            text = stringResource(KMR.strings.takimi_queue_accounted),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        // KMK -->
        summary.attempted?.let { count ->
            Text(stringResource(KMR.strings.takimi_queue_attempted, count), style = MaterialTheme.typography.bodySmall)
        }
        // KMK <--
        LinearProgressIndicator(
            progress = { fraction },
            modifier = Modifier.fillMaxWidth().height(8.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(summary.successful.toString(), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
                Text(stringResource(KMR.strings.takimi_queue_success), style = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.weight(1f)) {
                Text(summary.failed.toString(), style = MaterialTheme.typography.titleLarge, color = if (summary.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface)
                Text(stringResource(KMR.strings.takimi_queue_errors), style = MaterialTheme.typography.bodySmall)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Column(Modifier.weight(1f)) {
                Text(summary.deferred.toString(), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(KMR.strings.takimi_queue_postponed), style = MaterialTheme.typography.bodySmall)
            }
            Column(Modifier.weight(1f)) {
                Text(summary.unfinished.toString(), style = MaterialTheme.typography.titleLarge)
                Text(stringResource(KMR.strings.takimi_queue_unfinished), style = MaterialTheme.typography.bodySmall)
            }
        }
        Text(stringResource(KMR.strings.takimi_queue_skipped, summary.skipped), style = MaterialTheme.typography.bodySmall)
    }

    @Composable
    private fun DiagnosticCard(title: String, content: @Composable () -> Unit) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // KMK -->
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
                // KMK <--
                content()
            }
        }
    }
}
