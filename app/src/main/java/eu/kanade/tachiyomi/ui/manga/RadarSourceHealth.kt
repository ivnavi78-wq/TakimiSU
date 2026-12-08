package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.network.SourceFailureSignal
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class SourceHealthEntry(
    val sourceId: Long,
    val sourceName: String,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMillis: Long = 0L,
    val lastReason: String = "",
    val lastUpdatedMillis: Long = 0L,
) {
    fun isInCooldown(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return cooldownUntilMillis > nowMillis
    }

    fun remainingMinutes(nowMillis: Long = System.currentTimeMillis()): Long {
        val diff = cooldownUntilMillis - nowMillis
        if (diff <= 0L) return 0L
        return (diff / 60_000L).coerceAtLeast(1L)
    }
}

object RadarSourceHealth {
    private const val FILE_NAME = "takimisu_radar_source_health.json"
    private const val FAILURE_THRESHOLD = 3

    private val COOLDOWN_STEPS_MS = longArrayOf(
        TimeUnit.HOURS.toMillis(2),
        TimeUnit.HOURS.toMillis(6),
        TimeUnit.HOURS.toMillis(12),
    )
    private val RATE_LIMIT_COOLDOWN_MS = TimeUnit.MINUTES.toMillis(45)

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _entries = MutableStateFlow<Map<Long, SourceHealthEntry>>(emptyMap())
    val entries: StateFlow<Map<Long, SourceHealthEntry>> = _entries.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (storageFile == null) {
                storageFile = File(context.applicationContext.filesDir, FILE_NAME)
            }
            if (!loaded) {
                loadFromDiskLocked()
            }
        }
    }

    fun shouldSkipInBatch(sourceId: Long, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val entry = _entries.value[sourceId] ?: return false
        return entry.isInCooldown(nowMillis)
    }

    fun getActiveCooldowns(nowMillis: Long = System.currentTimeMillis()): List<SourceHealthEntry> {
        return _entries.value.values
            .filter { it.isInCooldown(nowMillis) }
            .sortedByDescending { it.cooldownUntilMillis }
    }

    fun recordSuccess(sourceId: Long) {
        synchronized(lock) {
            val entry = _entries.value[sourceId] ?: return
            // A concurrent successful request must not cancel a live cooldown.
            if (entry.isInCooldown()) return
            updateStateLocked(_entries.value - sourceId)
        }
    }

    fun recordFailure(
        sourceId: Long,
        sourceName: String,
        error: Throwable? = null,
        httpCode: Int? = null,
    ) {
        // Отмена корутины пользователем не является сбоем источника
        if (error is CancellationException && error !is TimeoutCancellationException) return

        val signal = error?.let { SourceFailureSignal.from(it) }
        if (signal?.deferred == true) return
        // A title restriction, missing chapter or login requirement is not a
        // general source outage. Authentication has its own background gate.
        if (httpCode in setOf(401, 404, 410, 451) ||
            signal?.httpCode in setOf(404, 410, 451) && signal?.rateLimited != true && signal?.challenge != true ||
            signal?.authentication == true && !signal.rateLimited && !signal.challenge
        ) return
        val effectiveCode = httpCode ?: signal?.protectionCode ?: signal?.httpCode
        val now = System.currentTimeMillis()
        val reason = classifyFailureReason(error, effectiveCode)
        val isRateLimit = effectiveCode == 429

        synchronized(lock) {
            val prev = _entries.value[sourceId]
            val previousFailures = prev?.takeIf {
                now - it.lastUpdatedMillis in 0..TimeUnit.HOURS.toMillis(24)
            }?.consecutiveFailures ?: 0
            val nextFailures = previousFailures.coerceIn(0, 1000) + 1

            val cooldownUntil = when {
                isRateLimit -> {
                    val stepIdx = (nextFailures - 1).coerceIn(0, COOLDOWN_STEPS_MS.lastIndex)
                    now + maxOf(RATE_LIMIT_COOLDOWN_MS, COOLDOWN_STEPS_MS[stepIdx] / 2L)
                }
                nextFailures >= FAILURE_THRESHOLD -> {
                    val stepIdx = (nextFailures - FAILURE_THRESHOLD).coerceIn(0, COOLDOWN_STEPS_MS.lastIndex)
                    now + COOLDOWN_STEPS_MS[stepIdx]
                }
                else -> prev?.cooldownUntilMillis ?: 0L
            }

            val updated = SourceHealthEntry(
                sourceId = sourceId,
                sourceName = sourceName.ifBlank { prev?.sourceName ?: "#$sourceId" },
                consecutiveFailures = nextFailures,
                cooldownUntilMillis = maxOf(cooldownUntil, prev?.cooldownUntilMillis ?: 0L),
                lastReason = reason,
                lastUpdatedMillis = now,
            )
            updateStateLocked(_entries.value + (sourceId to updated))
        }
    }

    fun clearSource(sourceId: Long) {
        synchronized(lock) {
            if (!_entries.value.containsKey(sourceId)) return
            updateStateLocked(_entries.value - sourceId)
        }
    }

    fun clearAll() {
        synchronized(lock) {
            if (_entries.value.isEmpty()) return
            updateStateLocked(emptyMap())
        }
    }

    private fun classifyFailureReason(error: Throwable?, httpCode: Int?): String {
        if (httpCode != null) {
            return when (httpCode) {
                403 -> "HTTP 403 (доступ запрещён)"
                429 -> "HTTP 429 (лимит запросов)"
                in 500..599 -> "HTTP $httpCode (ошибка сервера)"
                else -> "HTTP $httpCode"
            }
        }
        val msg = error?.message.orEmpty().lowercase()
        val cls = error?.javaClass?.simpleName.orEmpty().lowercase()
        return when {
            "cloudflare" in msg -> "Cloudflare"
            "timeout" in msg || "timeout" in cls -> "Таймаут ответа"
            "unknownhost" in cls || "connect" in cls -> "Нет связи с сайтом"
            else -> error?.javaClass?.simpleName ?: "Сбой источника"
        }
    }

    private fun updateStateLocked(next: Map<Long, SourceHealthEntry>) {
        _entries.value = next
        saveToDiskLocked(next)
    }

    private fun loadFromDiskLocked() {
        loaded = true
        val file = storageFile ?: return
        val now = System.currentTimeMillis()
        val parsed = runCatching {
            val raw = AtomicFile(file).readFully().toString(Charsets.UTF_8)
            json.decodeFromString<List<SourceHealthEntry>>(raw)
        }.getOrDefault(emptyList())
        // Убираем протухшие записи старше 24 часов
        val fresh = parsed
            .filter { it.isInCooldown(now) || (now - it.lastUpdatedMillis) < TimeUnit.HOURS.toMillis(24) }
            .associateBy { it.sourceId }
        _entries.value = fresh
    }

    private fun saveToDiskLocked(map: Map<Long, SourceHealthEntry>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(map.values.toList())
            val atomic = AtomicFile(file)
            val stream = atomic.startWrite()
            try {
                stream.write(payload.toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                atomic.failWrite(stream)
                throw e
            }
        }.onFailure { Log.e("RadarSourceHealth", "Cannot save source health") }
    }
}