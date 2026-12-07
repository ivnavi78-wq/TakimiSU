package eu.kanade.tachiyomi.ui.reader

import kotlin.math.abs
import tachiyomi.domain.chapter.model.Chapter
import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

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
        if (mangaId <= 0L || chapterId <= 0L || pageIndex < 0) return
        val id = makeId(mangaId, chapterId, pageIndex)
        val entry = PageBookmarkEntry(
            id = id,
            mangaId = mangaId,
            chapterId = chapterId,
            chapterNumber = chapterNumber,
            chapterName = chapterName.trim(),
            pageIndex = pageIndex,
            label = label.trim().take(80),
            createdAtMillis = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val next = _bookmarks.value.filterNot { it.id == id } + entry
            updateStateLocked(next)
        }
    }

    fun remove(bookmarkId: String) {
        synchronized(lock) {
            val next = _bookmarks.value.filterNot { it.id == bookmarkId }
            if (next.size != _bookmarks.value.size) {
                updateStateLocked(next)
            }
        }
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

    fun exportAll(): List<PageBookmarkEntry> = _bookmarks.value

    fun importAll(entries: List<PageBookmarkEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val map = _bookmarks.value.associateBy { it.id }.toMutableMap()
            entries.forEach { entry ->
                if (entry.mangaId > 0L && entry.chapterId > 0L && entry.pageIndex >= 0) {
                    val prev = map[entry.id]
                    if (prev == null || entry.createdAtMillis >= prev.createdAtMillis) {
                        map[entry.id] = entry
                    }
                }
            }
            updateStateLocked(map.values.toList())
        }
    }

    private fun makeId(mangaId: Long, chapterId: Long, pageIndex: Int): String {
        return "${mangaId}_${chapterId}_$pageIndex"
    }

    private fun updateStateLocked(next: List<PageBookmarkEntry>) {
        _bookmarks.value = next
        saveToDiskLocked(next)
    }

    private fun loadFromDiskLocked() {
        loaded = true
        val file = storageFile ?: return
        if (!file.exists()) return
        val parsed = runCatching {
            json.decodeFromString<List<PageBookmarkEntry>>(file.readText(Charsets.UTF_8))
        }.getOrDefault(emptyList())
        _bookmarks.value = parsed.distinctBy { it.id }
    }

    private fun saveToDiskLocked(list: List<PageBookmarkEntry>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(list)
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}