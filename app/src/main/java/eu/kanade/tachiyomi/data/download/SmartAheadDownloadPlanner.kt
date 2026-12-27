package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.chapter.service.ChapterIdentity
import java.io.File
import java.util.concurrent.TimeUnit

@Serializable
data class SmartAheadCompletion(
    val chapterId: Long,
    val mangaId: Long,
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String,
    val chapterName: String,
    val scanlator: String?,
    val completedAtMillis: Long,
    val artifactUri: String? = null,
    val artifactName: String? = null,
)

@Serializable
private data class SmartAheadStateFile(
    val recentReadAtByMangaId: Map<Long, Long> = emptyMap(),
    val autoDownloadedChapterIds: Set<Long> = emptySet(),
    val verifiedCompletions: List<SmartAheadCompletion> = emptyList(),
)

data class SmartAheadChapterItem(
    val chapterId: Long,
    val chapterNumber: Double,
    val isRead: Boolean,
    val isDownloaded: Boolean,
    val chapterName: String = "",
)

data class SmartAheadPlan(
    val chapterIdsToDownload: List<Long>,
    val chapterIdsToDelete: List<Long>,
)

object SmartAheadDownloadPlanner {
    const val ENABLED_PREF_KEY = "takimisu_smart_ahead_enabled_v1"
    const val AHEAD_COUNT_PREF_KEY = "takimisu_smart_ahead_count_v1"
    const val ACTIVE_WINDOW_DAYS_PREF_KEY = "takimisu_smart_ahead_days_v1"
    const val WIFI_ONLY_PREF_KEY = "takimisu_smart_ahead_wifi_only_v1"
    const val MIN_BATTERY_PREF_KEY = "takimisu_smart_ahead_min_battery_v1"
    const val CLEANUP_READ_PREF_KEY = "takimisu_smart_ahead_cleanup_read_v1"

    private const val FILE_NAME = "takimisu_smart_ahead_state.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private var recentReadMap: Map<Long, Long> = emptyMap()
    private var completions: Map<Long, SmartAheadCompletion> = emptyMap()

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

    fun recordMangaOpened(mangaId: Long, nowMillis: Long = System.currentTimeMillis()) {
        if (mangaId <= 0L) return
        synchronized(lock) {
            if (!loaded) return
            val cutoff = nowMillis - TimeUnit.DAYS.toMillis(30)
            val pruned = recentReadMap.filterValues { it >= cutoff } + (mangaId to nowMillis)
            if (saveToDiskLocked(pruned)) recentReadMap = pruned
        }
    }

    fun getActiveMangaIds(activeWindowDays: Int = 5, nowMillis: Long = System.currentTimeMillis()): Set<Long> {
        val cutoff = nowMillis - TimeUnit.DAYS.toMillis(activeWindowDays.coerceIn(1, 30).toLong())
        return synchronized(lock) {
            if (!loaded) emptySet() else recentReadMap.filterValues { it in cutoff..nowMillis }.keys.toSet()
        }
    }

    fun canRunNow(
        isOnWifi: Boolean,
        batteryPercent: Int,
        wifiOnly: Boolean = true,
        minBatteryPercent: Int = 30,
    ): Boolean {
        if (wifiOnly && !isOnWifi) return false
        if (batteryPercent !in 0..100 || batteryPercent < minBatteryPercent.coerceIn(0, 100)) return false
        return true
    }

    /**
     * По упорядоченному списку глав (от старых к новым) вычисляет:
     * 1) какие следующие [aheadCount] непрочитанных глав нужно докачать;
     * 2) какие прочитанные авто-скачанные главы можно безопасно удалить.
     */
    fun buildPlanForManga(
        orderedChapters: List<SmartAheadChapterItem>,
        aheadCount: Int = 2,
        cleanupRead: Boolean = true,
    ): SmartAheadPlan {
        if (orderedChapters.isEmpty()) return SmartAheadPlan(emptyList(), emptyList())

        // A completed URI can later identify a manual replacement. Never delete based on its path alone.
        val toDelete = emptyList<Long>()

        // Берём хвост после последней прочитанной главы (или с начала, если ещё не читали)
        val lastReadIdx = orderedChapters.indexOfLast { it.isRead }
        val startIdx = (lastReadIdx + 1).coerceAtLeast(0)
        // KMK --> A different translation of an already read chapter must not consume the next slot.
        if (startIdx >= orderedChapters.size) return SmartAheadPlan(emptyList(), toDelete)
        fun identityOf(chapter: SmartAheadChapterItem): Any {
            val identity = ChapterIdentity.identify(chapter.chapterName, chapter.chapterNumber)
            return when (identity.kind) {
                ChapterIdentity.Kind.UNKNOWN, ChapterIdentity.Kind.EXTRA -> chapter.chapterId
                else -> identity
            }
        }
        val read = orderedChapters.asSequence().take(startIdx).filter { it.isRead }.map(::identityOf).toHashSet()
        val grouped = LinkedHashMap<Any, SmartAheadChapterItem>()
        for (index in startIdx until orderedChapters.size) {
            val chapter = orderedChapters[index]
            val key = identityOf(chapter)
            if (key in read) continue
            // KMK <--
            val existing = grouped[key]
            if (existing == null || (!existing.isDownloaded && chapter.isDownloaded)) {
                grouped[key] = chapter
            }
        }
        val upcoming = grouped.values.take(aheadCount.coerceIn(1, 5))

        val toDownload = upcoming
            .filter { !it.isDownloaded }
            .map { it.chapterId }

        return SmartAheadPlan(
            chapterIdsToDownload = toDownload,
            chapterIdsToDelete = toDelete,
        )
    }

    fun recordVerifiedCompletion(record: SmartAheadCompletion) {
        if (record.chapterId <= 0L || record.mangaId <= 0L ||
            record.mangaUrl.isBlank() || record.chapterUrl.isBlank() ||
            record.artifactUri.isNullOrBlank() || record.artifactName.isNullOrBlank()
        ) {
            return
        }
        synchronized(lock) {
            if (!loaded) return
            completions = completions + (record.chapterId to record)
            if (!saveToDiskLocked()) {
                completions = emptyMap()
                loaded = false
            }
        }
    }

    fun verifiedCompletion(chapterId: Long): SmartAheadCompletion? =
        synchronized(lock) { if (loaded) completions[chapterId] else null }

    fun revokeMangaOwnership(mangaId: Long) = synchronized(lock) {
        unmarkAutoDownloaded(completions.values.filter { it.mangaId == mangaId }.map { it.chapterId })
    }

    fun revokeSourceOwnership(sourceId: Long) = synchronized(lock) {
        unmarkAutoDownloaded(completions.values.filter { it.sourceId == sourceId }.map { it.chapterId })
    }

    fun unmarkAutoDownloaded(chapterIds: Collection<Long>) {
        if (chapterIds.isEmpty()) return
        synchronized(lock) {
            val ids = chapterIds.toSet()
            if (ids.none { it in completions }) return
            completions = completions - ids
            if (!saveToDiskLocked()) {
                completions = emptyMap()
                loaded = false
            }
        }
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        if (!file.exists() && !File(file.path + ".bak").exists() && !File(file.path + ".new").exists()) {
            // KMK --> Previous state is invalid if storage was removed during a failed commit.
            recentReadMap = emptyMap()
            completions = emptyMap()
            // KMK <--
            loaded = true
            return
        }
        val parsed = runCatching {
            json.decodeFromString<SmartAheadStateFile>(AtomicFile(file).readFully().toString(Charsets.UTF_8))
        }.onFailure { Log.e("SmartAheadPlanner", "Cannot read planner state") }.getOrNull() ?: return
        recentReadMap = parsed.recentReadAtByMangaId
        // Legacy queue IDs never prove file ownership. Drop them on the next write.
        completions = parsed.verifiedCompletions.groupBy { it.chapterId }
            .mapNotNull { (id, records) -> records.singleOrNull()?.let { id to it } }.toMap()
        loaded = true
    }

    private fun saveToDiskLocked(recent: Map<Long, Long> = recentReadMap): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        return runCatching {
            val payload = json.encodeToString(
                SmartAheadStateFile(
                    recentReadAtByMangaId = recent,
                    verifiedCompletions = completions.values.toList(),
                ),
            )
            val atomic = AtomicFile(file)
            // KMK -->
            atomic.writeVerified(payload.toByteArray(Charsets.UTF_8))
            // KMK <--
        }.onFailure { Log.e("SmartAheadPlanner", "Cannot save planner state") }.isSuccess
    }
}
