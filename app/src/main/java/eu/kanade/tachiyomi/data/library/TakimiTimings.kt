package eu.kanade.tachiyomi.data.library

import android.os.SystemClock
import androidx.work.ListenableWorker
import eu.kanade.tachiyomi.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Opt-in local operation timings. No query, title, source ID, wall-clock timestamp,
 * URI, device identifier or exception text is stored. Bounded per-operation samples.
 */
internal object TakimiTimings {
    enum class Metric(val label: String) {
        APP_INITIALIZATION("Инициализация Application"),
        SYSTEM_COLD_FIRST_FRAME("Холодный запуск: первый кадр по данным Android"),
        MAIN_CREATE_PREDRAW("Главный экран: создание → подготовка кадра"),
        MAIN_RESUME_PREDRAW("Главный экран: возврат → подготовка кадра"),
        READER_CREATE_PREDRAW("Читалка: создание → подготовка кадра"),
        READER_RESUME_PREDRAW("Читалка: возврат → подготовка кадра"),
        READER_FIRST_IMAGE("Читалка: до первого декодированного изображения"),
        PROCESS_BACKGROUND("Время приложения в фоне"),
        LIBRARY_FILTER_SEARCH("Фильтрация и поиск библиотеки (старый показатель)"),
        LIBRARY_FILTER("Фильтрация библиотеки без запроса"),
        LIBRARY_SEARCH("Поиск с непустым запросом"),
        LIBRARY_GROUP_SORT("Группировка и сортировка библиотеки"),
        STATISTICS("Расчёт статистики"),
        STATS_ANALYTICS("Расчёт расширенной статистики"),
        STATS_SCANLATORS("Статистика: подсчёт переводчиков"),
        CHAPTER_LOAD("Подготовка списка страниц главы"),
        RADAR_SINGLE("Радар: одиночный запрос"),
        RADAR_BATCH("Радар: пакетная обработка"),
        MIGRATION_MOVE("Миграция: перенос"),
        MIGRATION_COPY("Миграция: копирование"),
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
    }

    @Serializable
    data class Sample(
        val elapsedMs: Long,
        val outcome: String,
        val foregroundAtStart: Boolean,
        val units: Int? = null,
        val javaUsedBytes: Long? = null,
        val nativeAllocatedBytes: Long? = null,
    )

    @Serializable
    data class Bucket(
        val versionCode: Int,
        val count: Long = 0,
        val samples: List<Sample> = emptyList(),
    )

    class Token internal constructor(
        internal val store: PreferenceStore,
        internal val consent: String,
        internal val metric: Metric,
        internal val started: Long,
        internal val foregroundAtStart: Boolean,
        internal val units: Int?,
    )

    private const val SAMPLE_LIMIT = 24

    @Volatile
    var foreground = false

    private fun preference(store: PreferenceStore, metric: Metric) =
        store.getString(Preference.appStateKey("takimisu_timing_v1_${metric.name.lowercase()}"), "")

    internal fun clear(store: PreferenceStore) {
        Metric.entries.forEach { preference(store, it).delete() }
    }

    private fun read(store: PreferenceStore, metric: Metric): Bucket? =
        runCatching { Json.decodeFromString(Bucket.serializer(), preference(store, metric).get()) }
            .getOrNull()?.takeIf { it.versionCode == BuildConfig.VERSION_CODE }

    fun begin(metric: Metric, started: Long = SystemClock.elapsedRealtime(), units: Int? = null): Token? {
        return try {
            val store = Injekt.get<PreferenceStore>()
            val consent = LibraryUpdateSummary.consentPreference(store).get()
            if (consent.isEmpty()) null else Token(store, consent, metric, started, foreground, units)
        } catch (_: Exception) {
            null
        }
    }

    fun finish(token: Token?, outcome: String = "returned", units: Int? = null) {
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
            )
            record(token.store, token.consent, token.metric, sample)
        } catch (_: Exception) {
            // Diagnostics are best-effort; never alter the measured operation's result.
        }
    }

    internal fun record(store: PreferenceStore, consent: String, metric: Metric, sample: Sample) {
        LibraryUpdateSummary.withConsent(store, consent) {
            val previous = read(store, metric) ?: Bucket(BuildConfig.VERSION_CODE)
            val updated = previous.copy(
                count = previous.count + 1,
                samples = (previous.samples + sample).takeLast(SAMPLE_LIMIT),
            )
            preference(store, metric).set(Json.encodeToString(Bucket.serializer(), updated))
        }
    }

    fun snapshot(store: PreferenceStore, consent: String): Map<Metric, Bucket> {
        var result = emptyMap<Metric, Bucket>()
        LibraryUpdateSummary.withConsent(store, consent) {
            result = Metric.entries.mapNotNull { metric -> read(store, metric)?.let { metric to it } }.toMap()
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

    suspend fun measureWorker(metric: Metric, block: suspend () -> ListenableWorker.Result): ListenableWorker.Result {
        val token = begin(metric)
        return try {
            block().also { result ->
                val outcome = when (result) {
                    ListenableWorker.Result.retry() -> "retry"
                    ListenableWorker.Result.failure() -> "worker_failure"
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
