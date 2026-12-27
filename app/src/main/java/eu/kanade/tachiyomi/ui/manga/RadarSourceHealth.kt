package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
data class SourceHealthEntry(
    val sourceId: Long,
    val sourceName: String,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMillis: Long = 0L,
    val lastReason: String = "",
    val lastUpdatedMillis: Long = 0L,
) {
    // KMK --> A wall-clock correction cannot turn a short local pause into hours.
    fun isInCooldown(nowMillis: Long = System.currentTimeMillis()): Boolean {
        return lastUpdatedMillis in 0L..nowMillis && cooldownUntilMillis > nowMillis
    }

    fun remainingMinutes(nowMillis: Long = System.currentTimeMillis()): Long {
        if (!isInCooldown(nowMillis)) return 0L
        val diff = cooldownUntilMillis - nowMillis
        return (diff / 60_000L).coerceAtLeast(1L)
    }
    // KMK <--
}

object RadarSourceHealth {
    private const val FILE_NAME = "takimisu_radar_source_health.json"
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
        if (!RadarHealthPolicy.shouldRecord(error, httpCode)) return
        val signal = error?.let(SourceFailureSignal::from)
        val effectiveCode = httpCode ?: signal?.protectionCode ?: signal?.httpCode
        val reason = classifyFailureReason(error, effectiveCode)
        val isRateLimit = effectiveCode == 429 || signal?.rateLimited == true
        val isChallenge = signal?.challenge == true

        synchronized(lock) {
            // KMK --> Timestamp in publication order so concurrent failures cannot reset the streak.
            val now = System.currentTimeMillis()
            // KMK <--
            val prev = _entries.value[sourceId]
            val streak = RadarFailureStreak(prev?.consecutiveFailures ?: 0, prev?.lastUpdatedMillis ?: now).next(now)
            val nextFailures = streak.count
            val pause = RadarHealthPolicy.pauseMillis(isRateLimit, isChallenge, nextFailures)
            val requestedDeadline = if (pause > 0L) now + pause else 0L
            // KMK -->
            val preserved = prev?.takeIf { it.isInCooldown(now) && it.cooldownUntilMillis >= requestedDeadline }
            // KMK <--

            val updated = SourceHealthEntry(
                sourceId = sourceId,
                sourceName = sourceName.ifBlank { prev?.sourceName ?: "#$sourceId" },
                consecutiveFailures = nextFailures,
                // KMK -->
                cooldownUntilMillis = preserved?.cooldownUntilMillis ?: requestedDeadline,
                lastReason = preserved?.lastReason ?: reason,
                // KMK <--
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
            // KMK --> Retry a failed clear even when the live pause list is already empty.
            updateStateLocked(emptyMap())
            // KMK <--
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
            .map { entry ->
                entry.copy(cooldownUntilMillis = RadarHealthPolicy.boundedDeadline(entry.lastUpdatedMillis, entry.cooldownUntilMillis, entry.lastReason))
            }
            .filter { it.isInCooldown(now) || RadarHealthPolicy.isRecent(it.lastUpdatedMillis, now) }
            .associateBy { it.sourceId }
        _entries.value = fresh
    }

    private fun saveToDiskLocked(map: Map<Long, SourceHealthEntry>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(map.values.toList())
            val atomic = AtomicFile(file)
            // KMK -->
            atomic.writeVerified(payload.toByteArray(Charsets.UTF_8))
            // KMK <--
        }.onFailure {
            // Keep the live transport pause. Stale persisted pauses must not survive a failed clear.
            AtomicFile(file).delete()
            Log.e("RadarSourceHealth", "Cannot save source health")
        }
    }
}
