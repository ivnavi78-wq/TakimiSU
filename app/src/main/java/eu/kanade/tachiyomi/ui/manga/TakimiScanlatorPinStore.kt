package eu.kanade.tachiyomi.ui.manga

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.data.backup.restore.PortableRestoreBatch
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.roundToLong

@Serializable
data class ScanlatorPinEntry(
    val mangaId: Long,
    val scanlator: String,
    val isManualPin: Boolean = false,
    val updatedAtMillis: Long = System.currentTimeMillis(),
)

data class ScanlatorChapterCandidate(
    val chapterId: Long,
    val chapterNumber: Double,
    val scanlator: String?,
    val isRead: Boolean = false,
)

object TakimiScanlatorPinStore {
    const val AUTO_PIN_ENABLED_PREF_KEY = "takimisu_scanlator_auto_pin_v1"
    const val SKIP_DUPE_BY_PIN_PREF_KEY = "takimisu_scanlator_skip_dupe_v1"
    private const val FILE_NAME = "takimisu_scanlator_pins.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()
    private val multiSpaceRegex = Regex("\\s+")
    private val groupSplitRegex = Regex("[,;&/+|]+")

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _pinsByManga = MutableStateFlow<Map<Long, ScanlatorPinEntry>>(emptyMap())
    val pinsByManga: StateFlow<Map<Long, ScanlatorPinEntry>> = _pinsByManga.asStateFlow()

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

    fun getPin(mangaId: Long): ScanlatorPinEntry? {
        if (mangaId <= 0L) return null
        return _pinsByManga.value[mangaId]
    }

    /**
     * Явное закрепление команды пользователем (не перезаписывается авто-чтением).
     */
    fun setManualPin(mangaId: Long, scanlator: String) {
        val clean = scanlator.trim()
        if (mangaId <= 0L || clean.isBlank()) return
        synchronized(lock) {
            val entry = ScanlatorPinEntry(
                mangaId = mangaId,
                scanlator = clean,
                isManualPin = true,
                updatedAtMillis = System.currentTimeMillis(),
            )
            updateStateLocked(_pinsByManga.value + (mangaId to entry))
        }
    }

    /**
     * Вызывается при открытии/прочтении главы. Обновляет предпочтительную команду,
     * если для тайтла не стоит жёсткий ручной пин.
     */
    fun recordLastReadScanlator(mangaId: Long, scanlator: String?) {
        val clean = scanlator?.trim().orEmpty()
        if (mangaId <= 0L || clean.isBlank()) return
        synchronized(lock) {
            val existing = _pinsByManga.value[mangaId]
            if (existing != null && existing.isManualPin) return
            if (existing != null && normalize(existing.scanlator) == normalize(clean)) return

            val entry = ScanlatorPinEntry(
                mangaId = mangaId,
                scanlator = clean,
                isManualPin = false,
                updatedAtMillis = System.currentTimeMillis(),
            )
            updateStateLocked(_pinsByManga.value + (mangaId to entry))
        }
    }

    fun clearPin(mangaId: Long) {
        if (mangaId <= 0L) return
        synchronized(lock) {
            if (!_pinsByManga.value.containsKey(mangaId)) return
            updateStateLocked(_pinsByManga.value - mangaId)
        }
    }

    /**
     * Из списка дублей одной главы выбирает версию предпочтительной команды.
     * Возвращает null, если выбирать не из чего или команда среди дублей не найдена.
     */
    fun pickPreferredDuplicate(
        mangaId: Long,
        duplicates: List<ScanlatorChapterCandidate>,
    ): ScanlatorChapterCandidate? {
        if (duplicates.size <= 1) return duplicates.firstOrNull()
        val pin = _pinsByManga.value[mangaId] ?: return null
        val targetNorm = normalize(pin.scanlator)
        if (targetNorm.isEmpty()) return null

        // 1. Точное совпадение команды
        duplicates.firstOrNull { cand ->
            normalize(cand.scanlator.orEmpty()) == targetNorm
        }?.let { return it }

        // 2. Совпадение по одной из команд в совместном переводе ("Team A & Team B")
        val targetTokens = splitTeams(pin.scanlator)
        if (targetTokens.isEmpty()) return null

        return duplicates.maxByOrNull { cand ->
            val candTokens = splitTeams(cand.scanlator.orEmpty())
            if (candTokens.isEmpty()) 0 else candTokens.intersect(targetTokens).size
        }?.takeIf { cand ->
            splitTeams(cand.scanlator.orEmpty()).any { it in targetTokens }
        }
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        synchronized(lock) {
            if (!loaded) return false
            val existing = _pinsByManga.value[fromId] ?: return true
            val updated = _pinsByManga.value.toMutableMap()
            if (replace) updated.remove(fromId)
            if (!updated.containsKey(toId)) {
                updated[toId] = existing.copy(mangaId = toId)
            }
            return updateStateLocked(updated)
        }
    }

    fun exportPins(): List<ScanlatorPinEntry> = _pinsByManga.value.values.toList()

    fun exportPinsStrict(): List<ScanlatorPinEntry> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _pinsByManga.value.values.toList()
    }

    fun importPins(entries: List<ScanlatorPinEntry>) {
        importPinsChecked(entries)
    }

    fun importPinsChecked(entries: List<ScanlatorPinEntry>): Boolean {
        return synchronized(lock) {
            if (!loaded || entries.any { it.mangaId <= 0L || it.scanlator.isBlank() }) return@synchronized false
            val merged = _pinsByManga.value.toMutableMap()
            entries.forEach { entry ->
                if (entry.mangaId > 0L && entry.scanlator.isNotBlank()) {
                    val prev = merged[entry.mangaId]
                    if (prev == null || (entry.isManualPin && !prev.isManualPin) ||
                        (entry.isManualPin == prev.isManualPin && entry.updatedAtMillis >= prev.updatedAtMillis)
                    ) {
                        merged[entry.mangaId] = entry
                    }
                }
            }
            if (merged == _pinsByManga.value) return@synchronized true
            updateStateLocked(merged)
        }
    }

    private fun normalize(raw: String): String {
        return raw.trim().lowercase().replace(multiSpaceRegex, " ")
    }

    private fun splitTeams(raw: String): Set<String> {
        return raw.split(groupSplitRegex)
            .asSequence()
            .map { normalize(it) }
            .filter { it.length >= 2 }
            .toSet()
    }

    // KMK -->
    internal fun restoreWith(batch: PortableRestoreBatch, write: () -> Boolean): Boolean =
        batch.change(lock, { _pinsByManga.value }, ::updateStateLocked, write)
    // KMK <--

    private fun updateStateLocked(next: Map<Long, ScanlatorPinEntry>): Boolean {
        if (!saveToDiskLocked(next)) return false
        _pinsByManga.value = next.toMap()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        val atomic = AtomicFile(file)
        try {
            val parsed = json.decodeFromString<List<ScanlatorPinEntry>>(atomic.readFully().toString(Charsets.UTF_8))
            _pinsByManga.value = parsed.filter { it.mangaId > 0L && it.scanlator.isNotBlank() }.associateBy { it.mangaId }
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                _pinsByManga.value = emptyMap()
                loaded = true
            } else {
                Log.e("TakimiScanlatorPinStore", "Cannot read stored data")
            }
        } catch (e: Exception) {
            Log.e("TakimiScanlatorPinStore", "Cannot read stored data")
        }
    }

    private fun saveToDiskLocked(map: Map<Long, ScanlatorPinEntry>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        val atomic = AtomicFile(file)
        return try {
            val payload = json.encodeToString(map.values.toList()).toByteArray(Charsets.UTF_8)
            // KMK -->
            atomic.writeVerified(payload)
            true
            // KMK <--
        } catch (e: Exception) {
            loaded = false
            Log.e("TakimiScanlatorPinStore", "Cannot save stored data")
            false
        }
    }

    fun <T> filterByPinnedScanlator(
        mangaId: Long,
        chapters: List<T>,
        selectedChapterId: Long,
        chapterId: (T) -> Long,
        chapterNumber: (T) -> Double,
        scanlator: (T) -> String?,
        isRead: (T) -> Boolean,
    ): List<T> {
        if (chapters.size <= 1 || getPin(mangaId) == null) return chapters

        val grouped = chapters
            .filter { chapterNumber(it).isFinite() && chapterNumber(it) >= 0.0 }
            .groupBy { (chapterNumber(it) * 1000.0).roundToLong() }

        val dropIds = HashSet<Long>()
        for ((_, group) in grouped) {
            if (group.size <= 1) continue
            val chosenId = group.firstOrNull { chapterId(it) == selectedChapterId }?.let(chapterId)
                ?: pickPreferredDuplicate(
                    mangaId = mangaId,
                    duplicates = group.map { ch ->
                        ScanlatorChapterCandidate(
                            chapterId = chapterId(ch),
                            chapterNumber = chapterNumber(ch),
                            scanlator = scanlator(ch),
                            isRead = isRead(ch),
                        )
                    },
                )?.chapterId

            if (chosenId != null) {
                group.forEach { ch ->
                    val id = chapterId(ch)
                    if (id != chosenId) dropIds += id
                }
            }
        }
        if (dropIds.isEmpty()) return chapters
        return chapters.filterNot { chapterId(it) in dropIds }
    }
}
