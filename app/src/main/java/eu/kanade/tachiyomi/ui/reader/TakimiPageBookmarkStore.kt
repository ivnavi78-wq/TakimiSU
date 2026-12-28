package eu.kanade.tachiyomi.ui.reader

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
import tachiyomi.domain.chapter.model.Chapter
import java.io.File
import kotlin.math.abs

@Serializable
data class PageBookmarkEntry(
    val id: String,
    val mangaId: Long,
    val chapterId: Long,
    val chapterNumber: Double,
    val chapterName: String,
    val pageIndex: Int, // 0-based
    val label: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
)

object TakimiPageBookmarkStore {
    private const val FILE_NAME = "takimisu_page_bookmarks.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _bookmarks = MutableStateFlow<List<PageBookmarkEntry>>(emptyList())
    val bookmarks: StateFlow<List<PageBookmarkEntry>> = _bookmarks.asStateFlow()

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

    fun getForManga(mangaId: Long): List<PageBookmarkEntry> {
        if (mangaId <= 0L) return emptyList()
        return _bookmarks.value
            .filter { it.mangaId == mangaId }
            .sortedWith(compareByDescending<PageBookmarkEntry> { it.chapterNumber }.thenBy { it.pageIndex })
    }

    fun isPageBookmarked(mangaId: Long, chapterId: Long, pageIndex: Int): Boolean {
        val key = makeId(mangaId, chapterId, pageIndex)
        return _bookmarks.value.any { it.id == key }
    }

    fun addOrUpdate(
        mangaId: Long,
        chapterId: Long,
        chapterNumber: Double,
        chapterName: String,
        pageIndex: Int,
        label: String,
    ) {
        addOrUpdateChecked(mangaId, chapterId, chapterNumber, chapterName, pageIndex, label)
    }

    fun addOrUpdateChecked(
        mangaId: Long,
        chapterId: Long,
        chapterNumber: Double,
        chapterName: String,
        pageIndex: Int,
        label: String,
    ): Boolean {
        if (mangaId <= 0L || chapterId <= 0L || pageIndex < 0) return false
        val id = makeId(mangaId, chapterId, pageIndex)
        val entry = PageBookmarkEntry(
            id = id,
            mangaId = mangaId,
            chapterId = chapterId,
            chapterNumber = chapterNumber.takeIf { it.isFinite() } ?: -1.0,
            chapterName = chapterName.trim(),
            pageIndex = pageIndex,
            label = label.trim().take(80),
            createdAtMillis = System.currentTimeMillis(),
        )
        return synchronized(lock) {
            val next = _bookmarks.value.filterNot { it.id == id } + entry
            updateStateLocked(next)
        }
    }

    fun remove(bookmarkId: String) {
        removeChecked(bookmarkId)
    }

    fun removeChecked(bookmarkId: String): Boolean = synchronized(lock) {
        if (!loaded) return@synchronized false
        val current = _bookmarks.value
        val next = current.filterNot { it.id == bookmarkId }
        if (next.size == current.size) return@synchronized true
        updateStateLocked(next)
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean) {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return
        synchronized(lock) {
            val hasAny = _bookmarks.value.any { it.mangaId == fromId }
            if (!hasAny) return
            val migrated = _bookmarks.value.mapNotNull { entry ->
                when {
                    entry.mangaId != fromId -> entry
                    replace -> entry.copy(
                        id = makeId(toId, entry.chapterId, entry.pageIndex),
                        mangaId = toId,
                    )
                    else -> entry
                }
            }
            val finalList = if (replace) {
                migrated.distinctBy { it.id }
            } else {
                val copied = _bookmarks.value
                    .filter { it.mangaId == fromId }
                    .map { it.copy(id = makeId(toId, it.chapterId, it.pageIndex), mangaId = toId) }
                (migrated + copied).distinctBy { it.id }
            }
            updateStateLocked(finalList)
        }
    }

    fun migrateMangaIdWithChapters(
        fromId: Long,
        toId: Long,
        targetChapters: List<Chapter>,
        replace: Boolean,
    ) {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return
        if (targetChapters.isEmpty()) return
        synchronized(lock) {
            val sourceEntries = _bookmarks.value.filter { it.mangaId == fromId }
            if (sourceEntries.isEmpty()) return
            val migratedIds = mutableSetOf<String>()
            val remapped = sourceEntries.mapNotNull { entry ->
                val matched = targetChapters.firstOrNull {
                    entry.chapterNumber >= 0.0 && it.isRecognizedNumber &&
                        abs(it.chapterNumber - entry.chapterNumber) < 0.001
                } ?: targetChapters.firstOrNull {
                    entry.chapterName.isNotBlank() && it.name.equals(entry.chapterName, ignoreCase = true)
                }
                if (matched != null) {
                    migratedIds += entry.id
                    entry.copy(
                        id = makeId(toId, matched.id, entry.pageIndex),
                        mangaId = toId,
                        chapterId = matched.id,
                        chapterNumber = matched.chapterNumber,
                        chapterName = matched.name,
                    )
                } else {
                    null
                }
            }
            val base = if (replace) _bookmarks.value.filterNot { it.id in migratedIds } else _bookmarks.value
            updateStateLocked((base + remapped).distinctBy { it.id })
        }
    }

    /** Only move page bookmarks with verified physical chapter identity. */
    fun migrateVerifiedPages(
        fromId: Long,
        toId: Long,
        sourceChapters: List<Chapter>,
        targetChapters: List<Chapter>,
        sameSource: Boolean,
        replace: Boolean,
        requireComplete: Boolean = false,
    ): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        val matches = tachiyomi.domain.chapter.service.ChapterMigrationPlan.resolve(sourceChapters, targetChapters)
            .mapNotNull { match ->
                tachiyomi.domain.chapter.service.ChapterMigrationPlan.pagePositionSource(match, sameSource)
                    ?.let { it.id to match.target }
            }.groupBy({ it.first }, { it.second })
        synchronized(lock) {
            if (!loaded) return false
            val original = _bookmarks.value
            val targets = original.associateBy { it.id }
            val moved = mutableSetOf<String>()
            val copies = original.filter { it.mangaId == fromId }.mapNotNull { entry ->
                val target = matches[entry.chapterId]?.singleOrNull() ?: return@mapNotNull null
                val copy = entry.copy(
                    id = makeId(toId, target.id, entry.pageIndex),
                    mangaId = toId,
                    chapterId = target.id,
                    chapterNumber = target.chapterNumber,
                    chapterName = target.name,
                )
                val existing = targets[copy.id]
                // Preserve both labels on collision by retaining the original entry.
                if (existing != null && existing.label != copy.label) return@mapNotNull null
                moved += entry.id
                if (existing == null) copy else null
            }
            if (requireComplete && original.any { it.mangaId == fromId && it.id !in moved }) return false
            val next = (original.filterNot { replace && it.id in moved } + copies).distinctBy { it.id }
            if (next == original) return true
            if (!saveToDiskLocked(next)) return false
            _bookmarks.value = next
            return true
        }
    }

    fun exportAll(): List<PageBookmarkEntry> = _bookmarks.value

    fun importAll(entries: List<PageBookmarkEntry>) {
        importAllChecked(entries)
    }

    fun importAllChecked(entries: List<PageBookmarkEntry>): Boolean = synchronized(lock) {
        if (!loaded) return@synchronized false
        if (entries.isEmpty()) return@synchronized true
        if (entries.any { it.mangaId <= 0L || it.chapterId <= 0L || it.pageIndex < 0 }) return@synchronized false
        val map = _bookmarks.value.associateBy { it.id }.toMutableMap()
        entries.forEach { entry ->
            val normalized = entry.copy(id = makeId(entry.mangaId, entry.chapterId, entry.pageIndex))
            val prev = map[normalized.id]
            // KMK -->
            if (prev != null && prev.createdAtMillis == normalized.createdAtMillis && prev.label != normalized.label) {
                return@synchronized false
            }
            if (prev == null || normalized.createdAtMillis > prev.createdAtMillis) {
                map[normalized.id] = normalized
            }
            // KMK <--
        }
        val next = map.values.toList()
        // KMK -->
        if (next == _bookmarks.value) return@synchronized true
        // KMK <--
        if (!saveToDiskLocked(next)) return@synchronized false
        _bookmarks.value = next
        true
    }

    fun isStorageAvailable(): Boolean = synchronized(lock) { loaded }

    fun exportAllStrict(): List<PageBookmarkEntry> = synchronized(lock) {
        check(loaded) { "Page bookmark storage is unavailable" }
        _bookmarks.value.toList()
    }

    private fun makeId(mangaId: Long, chapterId: Long, pageIndex: Int): String {
        return "${mangaId}_${chapterId}_$pageIndex"
    }

    // KMK -->
    internal fun restoreWith(batch: PortableRestoreBatch, write: () -> Boolean): Boolean =
        batch.change(lock, { _bookmarks.value }, ::updateStateLocked, write)
    // KMK <--

    private fun updateStateLocked(next: List<PageBookmarkEntry>): Boolean {
        if (!saveToDiskLocked(next)) return false
        _bookmarks.value = next.toList()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        val atomic = AtomicFile(file)
        try {
            val parsed = json.decodeFromString<List<PageBookmarkEntry>>(atomic.readFully().toString(Charsets.UTF_8))
            _bookmarks.value = parsed.filter { it.mangaId > 0L && it.chapterId > 0L && it.pageIndex >= 0 }.map { it.copy(id = makeId(it.mangaId, it.chapterId, it.pageIndex)) }.distinctBy { it.id }
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                _bookmarks.value = emptyList()
                loaded = true
            } else {
                Log.e("TakimiPageBookmarkStore", "Cannot read stored data")
            }
        } catch (e: Exception) {
            Log.e("TakimiPageBookmarkStore", "Cannot read stored data")
        }
    }

    private fun saveToDiskLocked(list: List<PageBookmarkEntry>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        val atomic = AtomicFile(file)
        return try {
            val payload = json.encodeToString(list).toByteArray(Charsets.UTF_8)
            // KMK -->
            atomic.writeVerified(payload)
            true
            // KMK <--
        } catch (e: Exception) {
            loaded = false
            Log.e("TakimiPageBookmarkStore", "Cannot save stored data")
            false
        }
    }
}
