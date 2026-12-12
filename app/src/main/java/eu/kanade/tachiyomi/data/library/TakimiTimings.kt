package eu.kanade.tachiyomi.data.library

import android.os.SystemClock
import androidx.work.ListenableWorker
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.concurrent.atomic.AtomicLong

/**
 * Opt-in local operation timings. No query, title, source ID, wall-clock timestamp,
 * URI, device identifier or exception text is stored. Bounded per-operation samples.
 */
internal object TakimiTimings {
    enum class Metric(val label: String) {
        APP_INITIALIZATION("Инициализация Application"),
        SYSTEM_COLD_FIRST_FRAME("Холодный запуск: первый кадр по данным Android"),
        PROCESS_FIRST_ACTIVITY_PREDRAW("Старт процесса → подготовка первого кадра Activity"),
        SYSTEM_STARTUP_STATUS("Доступность системного замера запуска"),
        MAIN_FRAMES("Кадры главного экрана"),
        READER_FRAMES("Кадры читалки"),
        FOREGROUND_MEMORY("Память на переднем плане: периодический снимок"),
        BACKGROUND_MEMORY("Память в фоне: периодический снимок"),
        MAIN_CREATE_PREDRAW("Главный экран: создание → подготовка кадра"),
        MAIN_RESUME_PREDRAW("Главный экран: возврат → подготовка кадра"),
        READER_CREATE_PREDRAW("Читалка: создание → подготовка кадра"),
        READER_RESUME_PREDRAW("Читалка: возврат → подготовка кадра"),
        READER_FIRST_IMAGE("Читалка: до первого декодированного изображения"),
        READER_SELECTED_IMAGE("Читалка: выбранная страница → готовность изображения"),
        PROCESS_BACKGROUND("Время приложения в фоне"),
        LIBRARY_FILTER_SEARCH("Фильтрация и поиск библиотеки (старый показатель)"),
        LIBRARY_FILTER("Фильтрация библиотеки без запроса"),
        LIBRARY_SEARCH("Поиск с непустым запросом"),
        LIBRARY_GROUP_SORT("Группировка и сортировка библиотеки"),
        STATISTICS("Расчёт статистики"),
        STATS_ANALYTICS("Расчёт расширенной статистики"),
        STATS_SCANLATORS("Статистика: подсчёт переводчиков"),
        CHAPTER_LOAD("Подготовка списка страниц главы"),
        READER_IMAGE_CACHE("Изображение: локальный кэш"),
        READER_IMAGE_SOURCE("Изображение: обращение к источнику"),
        READER_IMAGE_FAILURE("Изображение: незавершённая загрузка"),
        RADAR_SINGLE("Радар: одиночный запрос"),
        RADAR_SCREEN_MANUAL("Радар: ручная проверка с экрана тайтла"),
        RADAR_SCREEN_AUTO("Радар: автоматическая проверка с экрана тайтла"),
        RADAR_BATCH("Радар: пакетная обработка"),
        // KMK -->
        MIGRATION_SEARCH("Поиск замены при переносе"),
        REPAIR_SEARCH("Поиск замены в Радаре"),
        DUPLICATE_SCAN("Поиск скрытых дублей"),
        // KMK <--
        MIGRATION_MOVE("Миграция: перенос"),
        MIGRATION_COPY("Миграция: копирование"),
        LIBRARY_COVER_NETWORK("Сетевой запрос обложки библиотеки до ответа"),
        LIBRARY_UPDATE_MANUAL("Полное ручное обновление библиотеки"),
        LIBRARY_UPDATE_AUTO("Полное фоновое обновление библиотеки"),
        BACKUP_CREATE("Создание бэкапа: работа задачи"),
        BACKUP_PAYLOAD("Бэкап: подготовка данных"),
        BACKUP_WRITE("Бэкап: запись файла"),
        BACKUP_VERIFY("Бэкап: проверка записанного файла"),
        BACKUP_FAILURE("Бэкап: причина ошибки"),
        BACKUP_RESTORE("Восстановление: работа задачи"),
        SYNC("Синхронизация: работа задачи"),
        DOWNLOAD_WORKER("Загрузка: работа очереди"),
        DOWNLOAD_CHAPTER("Загрузка отдельной главы"),
    }

    @Serializable
    data class Sample(
        val elapsedMs: Long,
        val outcome: String,
        val foregroundAtStart: Boolean,
        val units: Int? = null,
        val javaUsedBytes: Long? = null,
        val nativeAllocatedBytes: Long? = null,
        val pssKb: Long? = null,
        val frameCount: Int? = null,
        val deadlineCount: Int? = null,
        val missedDeadlines: Int? = null,
        val droppedCallbacks: Int? = null,
        val frameTotalNs: Long? = null,
        val frameMaxNs: Long? = null,
        val conditions: Conditions? = null,
        val conditionsAgeMs: Long? = null,
        val dataPath: String? = null,
        val batteryCurrentUa: Long? = null,
        val deviceChargeDeltaUah: Long? = null,
        val deviceEnergyDeltaNwh: Long? = null,
        val processCpuDeltaMs: Long? = null,
        // KMK -->
        val gcCountDelta: Long? = null,
        val gcTimeDeltaMs: Long? = null,
        // KMK <--
        val uidRxDeltaBytes: Long? = null,
        val uidTxDeltaBytes: Long? = null,
        val intervalMs: Long? = null,
        val reasonCounts: Map<String, Int>? = null,
    )

    @Serializable
    data class Bucket(
        val versionCode: Int,
        val count: Long = 0,
        val samples: List<Sample> = emptyList(),
        val maxSampledHeapBytes: Long? = null,
        val maxSampledPssKb: Long? = null,
    )

    @Serializable
    data class Conditions(
        val thermalStatus: Int? = null,
        val batteryTemperatureTenthsC: Int? = null,
        val powerSave: Boolean? = null,
        val charging: Boolean? = null,
        val transport: String? = null,
        val validated: Boolean? = null,
        val metered: Boolean? = null,
        // KMK -->
        val backgroundRestricted: Boolean? = null,
        val batteryExempt: Boolean? = null,
        // KMK <--
    )

    private data class ConditionsSnapshot(val consent: String, val sampledAt: Long, val value: Conditions)

    @Volatile
    private var conditionsSnapshot: ConditionsSnapshot? = null

    private data class ResourceCounters(
        val consent: String,
        val sampledAt: Long,
        val foreground: Boolean,
        val foregroundEpoch: Long,
        val charging: Boolean?,
        val chargeUah: Long?,
        val energyNwh: Long?,
        val cpuMs: Long,
        val gcCount: Long?,
        val gcTimeMs: Long?,
        val rxBytes: Long?,
        val txBytes: Long?,
    )

    @Volatile
    private var previousCounters: ResourceCounters? = null

    // Reuse the existing memory sampling loop; no per-operation system service queries.
    fun sampleConditions(context: android.content.Context, consent: String) {
        conditionsSnapshot = readConditions(context)?.let { ConditionsSnapshot(consent, SystemClock.elapsedRealtime(), it) }
    }

    // KMK --> Reuse the same anonymous fields for the two boundaries of an opted-in update.
    fun readConditions(context: android.content.Context): Conditions? =
        try {
            val power = context.getSystemService(android.os.PowerManager::class.java)
            val battery = context.registerReceiver(null, android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED))
            val network = context.getSystemService(android.net.ConnectivityManager::class.java)
            val capabilities = network?.activeNetwork?.let { network.getNetworkCapabilities(it) }
            val transport = when {
                capabilities == null -> "unavailable"
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> "cellular"
                capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_ETHERNET) -> "ethernet"
                else -> "other"
            }
            Conditions(
                thermalStatus = power?.currentThermalStatus,
                batteryTemperatureTenthsC = battery?.getIntExtra(android.os.BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE },
                powerSave = power?.isPowerSaveMode,
                charging = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, -1)?.takeIf { it >= 0 }?.let { it != 0 },
                transport = transport,
                validated = capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                metered = capabilities?.let { !it.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_NOT_METERED) },
                backgroundRestricted = context.getSystemService(android.app.ActivityManager::class.java)?.isBackgroundRestricted,
                batteryExempt = power?.isIgnoringBatteryOptimizations(context.packageName),
            )
        } catch (_: Exception) {
            null
        }
    // KMK <--

    class Token internal constructor(
        internal val store: PreferenceStore,
        internal val consent: String,
        internal val metric: Metric,
        internal val started: Long,
        internal val foregroundAtStart: Boolean,
        internal val units: Int?,
        internal val conditions: Conditions?,
        internal val conditionsAgeMs: Long?,
    )

    private const val SAMPLE_LIMIT = 24

    data class StorageCost(
        val writes: Long = 0,
        val totalNs: Long = 0,
        val maxNs: Long = 0,
        val mainWrites: Long = 0,
        val mainTotalNs: Long = 0,
        val droppedSamples: Long = 0,
    )
    private var storageCost = StorageCost()
    private val droppedSamples = AtomicLong(0L)

    private sealed interface PendingWrite {
        data class Measurement(
            val store: PreferenceStore,
            val consent: String,
            val metric: Metric,
            val sample: Sample,
            val versionCode: Int,
        ) : PendingWrite

        data class Barrier(val completed: CompletableDeferred<Unit>) : PendingWrite
    }

    // Only created after the first opt-in measurement. The rendering thread
    // never waits for encoding, preferences, or a full queue.
    private val writer = lazy {
        Channel<PendingWrite>(256).also { channel ->
            CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                for (pending in channel) {
                    when (pending) {
                        is PendingWrite.Barrier -> pending.completed.complete(Unit)
                        is PendingWrite.Measurement -> {
                            try {
                                record(pending.store, pending.consent, pending.metric, pending.sample, pending.versionCode)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                if (LibraryUpdateSummary.consentPreference(pending.store).get() == pending.consent) {
                                    droppedSamples.incrementAndGet()
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    internal fun enqueue(
        store: PreferenceStore,
        consent: String,
        metric: Metric,
        sample: Sample,
        versionCode: Int = BuildConfig.VERSION_CODE,
    ) {
        if (consent.isEmpty() || LibraryUpdateSummary.consentPreference(store).get() != consent) return
        if (writer.value.trySend(PendingWrite.Measurement(store, consent, metric, sample, versionCode)).isFailure) {
            droppedSamples.incrementAndGet()
        }
    }

    /** Export includes all previously queued samples without blocking the UI thread. */
    suspend fun flushPending() {
        if (!writer.isInitialized()) return
        val completed = CompletableDeferred<Unit>()
        writer.value.send(PendingWrite.Barrier(completed))
        completed.await()
    }
    private data class DecodedBucket(val raw: String, val bucket: Bucket?)
    private var cachedStore: PreferenceStore? = null
    private val decodedBuckets = mutableMapOf<Metric, DecodedBucket>()

    fun storageCost(store: PreferenceStore, consent: String): StorageCost {
        var cost = StorageCost()
        LibraryUpdateSummary.withConsent(store, consent) { cost = storageCost.copy(droppedSamples = droppedSamples.get()) }
        return cost
    }

    @Volatile
    private var foregroundEpoch = 0L

    @Volatile
    var foreground = false
        set(value) {
            if (field != value) {
                field = value
                foregroundEpoch++
            }
        }

    private fun preference(store: PreferenceStore, metric: Metric) =
        store.getString(Preference.appStateKey("takimisu_timing_v1_${metric.name.lowercase()}"), "")

    private fun historyPreference(store: PreferenceStore, metric: Metric) =
        store.getString(Preference.appStateKey("takimisu_timing_history_v1_${metric.name.lowercase()}"), "")

    private fun readHistory(store: PreferenceStore, metric: Metric): List<Bucket> =
        runCatching { Json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(Bucket.serializer()), historyPreference(store, metric).get()) }.getOrDefault(emptyList())

    // KMK -->
    internal fun clearMemoryAndListKeys(store: PreferenceStore): List<String> {
        conditionsSnapshot = null
        previousCounters = null
        storageCost = StorageCost()
        droppedSamples.set(0L)
        cachedStore = null
        decodedBuckets.clear()
        return Metric.entries.flatMap {
            listOf(preference(store, it).key(), historyPreference(store, it).key())
        }
    }
    // KMK <--

    // Called under the existing consent lock. The raw preference remains authoritative.
    private fun read(store: PreferenceStore, metric: Metric): Bucket? {
        if (cachedStore !== store) {
            cachedStore = store
            decodedBuckets.clear()
        }
        val raw = preference(store, metric).get()
        decodedBuckets[metric]?.takeIf { it.raw == raw }?.let { return it.bucket }
        val bucket = runCatching { Json.decodeFromString(Bucket.serializer(), raw) }.getOrNull()
        decodedBuckets[metric] = DecodedBucket(raw, bucket)
        return bucket
    }

    fun begin(metric: Metric, started: Long = SystemClock.elapsedRealtime(), units: Int? = null): Token? {
        return try {
            val store = Injekt.get<PreferenceStore>()
            val consent = LibraryUpdateSummary.consentPreference(store).get()
            if (consent.isEmpty()) return null
            val snapshot = conditionsSnapshot?.takeIf { it.consent == consent && it.sampledAt <= started && started - it.sampledAt <= 60_000L }
            Token(store, consent, metric, started, foreground, units, snapshot?.value, snapshot?.let { started - it.sampledAt })
        } catch (_: Exception) {
            null
        }
    }

    fun finish(
        token: Token?,
        outcome: String = "returned",
        units: Int? = null,
        dataPath: String? = null,
        metric: Metric? = null,
        reasonCounts: Map<String, Int>? = null,
    ) {
        if (token == null) return
        val elapsed = (SystemClock.elapsedRealtime() - token.started).coerceAtLeast(0L)
        try {
            val runtime = Runtime.getRuntime()
            val sample = Sample(
                elapsed,
                outcome,
                token.foregroundAtStart,
                units ?: token.units,
                runtime.totalMemory() - runtime.freeMemory(),
                android.os.Debug.getNativeHeapAllocatedSize(),
                conditions = token.conditions,
                conditionsAgeMs = token.conditionsAgeMs,
                dataPath = dataPath,
                reasonCounts = reasonCounts,
            )
            enqueue(token.store, token.consent, metric ?: token.metric, sample)
        } catch (_: Exception) {
            // Diagnostics are best-effort; never alter the measured operation's result.
        }
    }

    internal fun record(store: PreferenceStore, consent: String, metric: Metric, sample: Sample, versionCode: Int = BuildConfig.VERSION_CODE) {
        val started = System.nanoTime()
        LibraryUpdateSummary.withConsent(store, consent) {
            val stored = read(store, metric)
            if (stored != null && stored.versionCode != versionCode) {
                val history = (listOf(stored) + readHistory(store, metric))
                    .filter { it.versionCode != versionCode }
                    .distinctBy { it.versionCode }.sortedByDescending { it.versionCode }.take(2)
                historyPreference(store, metric).set(Json.encodeToString(kotlinx.serialization.builtins.ListSerializer(Bucket.serializer()), history))
            }
            val previous = stored?.takeIf { it.versionCode == versionCode } ?: Bucket(versionCode)
            val updated = previous.copy(
                count = previous.count + 1,
                samples = (previous.samples + sample).takeLast(SAMPLE_LIMIT),
                maxSampledHeapBytes = listOfNotNull(previous.maxSampledHeapBytes, sample.javaUsedBytes?.let { it + (sample.nativeAllocatedBytes ?: 0L) }).maxOrNull(),
                maxSampledPssKb = listOfNotNull(previous.maxSampledPssKb, sample.pssKb).maxOrNull(),
            )
            val encoded = Json.encodeToString(Bucket.serializer(), updated)
            preference(store, metric).set(encoded)
            decodedBuckets[metric] = DecodedBucket(encoded, updated)
            val elapsed = (System.nanoTime() - started).coerceAtLeast(0L)
            val onMain = runCatching { android.os.Looper.getMainLooper()?.thread === Thread.currentThread() }.getOrDefault(false)
            val cost = storageCost
            storageCost = StorageCost(cost.writes + 1, cost.totalNs + elapsed, maxOf(cost.maxNs, elapsed), cost.mainWrites + if (onMain) 1 else 0, cost.mainTotalNs + if (onMain) elapsed else 0L)
        }
    }

    fun recordMemory(context: android.content.Context) {
        val epoch = foregroundEpoch
        val metric = if (foreground) Metric.FOREGROUND_MEMORY else Metric.BACKGROUND_MEMORY
        val token = begin(metric) ?: return
        try {
            val runtime = Runtime.getRuntime()
            val info = android.os.Debug.MemoryInfo()
            android.os.Debug.getMemoryInfo(info)
            val battery = context.getSystemService(android.os.BatteryManager::class.java)
            fun batteryProperty(property: Int): Long? = runCatching {
                battery?.getLongProperty(property)?.takeUnless { it == Long.MIN_VALUE }
            }.getOrNull()
            val now = ResourceCounters(
                consent = token.consent,
                sampledAt = SystemClock.elapsedRealtime(),
                foreground = token.foregroundAtStart,
                foregroundEpoch = epoch,
                charging = token.conditions?.charging,
                chargeUah = batteryProperty(android.os.BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER)?.takeIf { it >= 0 },
                energyNwh = batteryProperty(android.os.BatteryManager.BATTERY_PROPERTY_ENERGY_COUNTER)?.takeIf { it >= 0 },
                cpuMs = android.os.Process.getElapsedCpuTime(),
                // KMK --> Read ART counters only at the existing opt-in memory interval.
                gcCount = android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull(),
                gcTimeMs = android.os.Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull(),
                // KMK <--
                rxBytes = android.net.TrafficStats.getUidRxBytes(android.os.Process.myUid()).takeIf { it >= 0 },
                txBytes = android.net.TrafficStats.getUidTxBytes(android.os.Process.myUid()).takeIf { it >= 0 },
            )
            val previous = previousCounters?.takeIf {
                it.consent == now.consent && it.foreground == now.foreground &&
                    it.foregroundEpoch == epoch && foregroundEpoch == epoch &&
                    now.sampledAt - it.sampledAt in 1L..60_000L
            }
            previousCounters = now.takeIf { foregroundEpoch == epoch }
            fun delta(before: Long?, after: Long?): Long? =
                if (before != null && after != null && after >= before) after - before else null
            val sameCharging = previous?.charging != null && previous.charging == now.charging
            enqueue(
                token.store,
                token.consent,
                metric,
                Sample(
                    elapsedMs = 0L,
                    outcome = "snapshot",
                    foregroundAtStart = token.foregroundAtStart,
                    javaUsedBytes = runtime.totalMemory() - runtime.freeMemory(),
                    nativeAllocatedBytes = android.os.Debug.getNativeHeapAllocatedSize(),
                    pssKb = info.totalPss.toLong(),
                    batteryCurrentUa = batteryProperty(android.os.BatteryManager.BATTERY_PROPERTY_CURRENT_NOW),
                    deviceChargeDeltaUah = if (sameCharging) previous?.chargeUah?.let { before -> now.chargeUah?.minus(before) } else null,
                    deviceEnergyDeltaNwh = if (sameCharging) previous?.energyNwh?.let { before -> now.energyNwh?.minus(before) } else null,
                    processCpuDeltaMs = delta(previous?.cpuMs, now.cpuMs),
                    gcCountDelta = delta(previous?.gcCount, now.gcCount),
                    gcTimeDeltaMs = delta(previous?.gcTimeMs, now.gcTimeMs),
                    uidRxDeltaBytes = delta(previous?.rxBytes, now.rxBytes),
                    uidTxDeltaBytes = delta(previous?.txBytes, now.txBytes),
                    intervalMs = previous?.let { now.sampledAt - it.sampledAt },
                    conditions = token.conditions,
                    conditionsAgeMs = token.conditionsAgeMs,
                ),
            )
        } catch (_: Exception) {
            // Optional diagnostic only.
        }
    }

    data class ExportSnapshot(
        val current: Map<Metric, Bucket>,
        val history: List<Pair<Metric, Bucket>>,
        val lastUpdate: LibraryUpdateSummary?,
        val updateHistory: List<LibraryUpdateSummary>,
        val storageCost: StorageCost,
    )

    fun exportSnapshot(store: PreferenceStore, consent: String): ExportSnapshot? {
        var result: ExportSnapshot? = null
        LibraryUpdateSummary.withConsent(store, consent) {
            result = ExportSnapshot(
                snapshot(store, consent),
                history(store, consent),
                LibraryUpdateSummary.decode(LibraryUpdateSummary.preference(store).get()),
                LibraryUpdateSummary.history(store, consent),
                storageCost(store, consent),
            )
        }
        return result
    }

    fun snapshot(store: PreferenceStore, consent: String): Map<Metric, Bucket> {
        var result = emptyMap<Metric, Bucket>()
        LibraryUpdateSummary.withConsent(store, consent) {
            result = Metric.entries.mapNotNull { metric -> read(store, metric)?.takeIf { it.versionCode == BuildConfig.VERSION_CODE }?.let { metric to it } }.toMap()
        }
        return result
    }

    fun history(store: PreferenceStore, consent: String): List<Pair<Metric, Bucket>> {
        var result = emptyList<Pair<Metric, Bucket>>()
        LibraryUpdateSummary.withConsent(store, consent) {
            result = Metric.entries.flatMap { metric ->
                (listOfNotNull(read(store, metric)) + readHistory(store, metric))
                    .filter { it.versionCode != BuildConfig.VERSION_CODE }
                    .distinctBy { it.versionCode }.sortedByDescending { it.versionCode }.take(2)
                    .map { metric to it }
            }
        }
        return result
    }

    suspend inline fun <T> measure(metric: Metric, units: Int? = null, block: () -> T): T {
        val token = begin(metric, units = units)
        return try {
            block().also { finish(token) }
        } catch (e: CancellationException) {
            finish(token, "cancelled")
            throw e
        } catch (e: Throwable) {
            finish(token, "threw")
            throw e
        }
    }

    // KMK -->
    suspend fun measureWorker(
        metric: Metric,
        failureOutcome: () -> String = { "worker_failure" },
        block: suspend () -> ListenableWorker.Result,
    ): ListenableWorker.Result {
        // KMK <--
        val token = begin(metric)
        return try {
            block().also { result ->
                val outcome = when (result) {
                    ListenableWorker.Result.retry() -> "retry"
                    ListenableWorker.Result.failure() -> failureOutcome()
                    else -> "returned"
                }
                finish(token, outcome)
            }
        } catch (e: CancellationException) {
            finish(token, "cancelled")
            throw e
        } catch (e: Throwable) {
            finish(token, "threw")
            throw e
        }
    }
}
