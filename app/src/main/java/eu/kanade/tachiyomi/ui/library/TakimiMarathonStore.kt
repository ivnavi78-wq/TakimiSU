package eu.kanade.tachiyomi.ui.library

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@Serializable
private data class MarathonQueueStateFile(
    val mangaIds: List<Long> = emptyList(),
)

object TakimiMarathonStore {
    const val AUTO_NEXT_ENABLED_PREF_KEY = "takimisu_marathon_auto_next_v1"
    private const val FILE_NAME = "takimisu_marathon_queue.json"

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _queue = MutableStateFlow<List<Long>>(emptyList())
    val queue: StateFlow<List<Long>> = _queue.asStateFlow()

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

    fun isInQueue(mangaId: Long): Boolean = mangaId > 0L && mangaId in _queue.value

    fun indexOf(mangaId: Long): Int = if (mangaId <= 0L) -1 else _queue.value.indexOf(mangaId)

    fun enqueue(mangaId: Long): Boolean {
        if (mangaId <= 0L) return false
        synchronized(lock) {
            if (mangaId in _queue.value) return false
            return updateStateLocked(_queue.value + mangaId)
        }
    }

    fun enqueueAll(mangaIds: Collection<Long>): Int {
        val clean = mangaIds.filter { it > 0L }.distinct()
        if (clean.isEmpty()) return 0
        synchronized(lock) {
            val existing = _queue.value.toSet()
            val toAdd = clean.filter { it !in existing }
            if (toAdd.isEmpty()) return 0
            return if (updateStateLocked(_queue.value + toAdd)) toAdd.size else 0
        }
    }

    fun toggle(mangaId: Long): Boolean {
        if (mangaId <= 0L) return false
        synchronized(lock) {
            val cur = _queue.value
            return if (mangaId in cur) {
                !updateStateLocked(cur.filterNot { it == mangaId })
            } else {
                updateStateLocked(cur + mangaId)
            }
        }
    }

    fun remove(mangaId: Long) {
        if (mangaId <= 0L) return
        synchronized(lock) {
            val next = _queue.value.filterNot { it == mangaId }
            if (next.size != _queue.value.size) {
                updateStateLocked(next)
            }
        }
    }

    fun moveUp(mangaId: Long) {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOf(mangaId)
            if (idx <= 0) return
            val tmp = list[idx - 1]
            list[idx - 1] = list[idx]
            list[idx] = tmp
            updateStateLocked(list)
        }
    }

    fun moveDown(mangaId: Long) {
        synchronized(lock) {
            val list = _queue.value.toMutableList()
            val idx = list.indexOf(mangaId)
            if (idx < 0 || idx >= list.lastIndex) return
            val tmp = list[idx + 1]
            list[idx + 1] = list[idx]
            list[idx] = tmp
            updateStateLocked(list)
        }
    }

    fun clear() {
        synchronized(lock) {
            if (_queue.value.isNotEmpty()) {
                updateStateLocked(emptyList())
            }
        }
    }

    fun peekNextFor(currentMangaId: Long): Long? {
        val list = _queue.value
        if (list.isEmpty()) return null
        val idx = list.indexOf(currentMangaId)
        return if (idx >= 0) {
            list.getOrNull(idx + 1) ?: list.firstOrNull { it != currentMangaId }
        } else {
            list.firstOrNull()
        }
    }

    fun consumeAndGetNext(finishedMangaId: Long): Long? {
        synchronized(lock) {
            val list = _queue.value
            if (list.isEmpty()) return null
            val idx = list.indexOf(finishedMangaId)
            val nextId = if (idx >= 0) {
                list.getOrNull(idx + 1) ?: list.firstOrNull { it != finishedMangaId }
            } else {
                list.firstOrNull()
            }
            if (idx >= 0) {
                if (!updateStateLocked(list.filterNot { it == finishedMangaId })) return null
            }
            return nextId
        }
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        synchronized(lock) {
            if (!loaded) return false
            val cur = _queue.value
            if (fromId !in cur) return true
            val next = if (replace) {
                cur.map { if (it == fromId) toId else it }.distinct()
            } else {
                (cur + toId).distinct()
            }
            return updateStateLocked(next)
        }
    }

    fun exportQueue(): List<Long> = _queue.value

    fun exportQueueStrict(): List<Long> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _queue.value.toList()
    }

    fun importQueue(ids: List<Long>) {
        importQueueChecked(ids)
    }

    fun importQueueChecked(ids: List<Long>): Boolean = synchronized(lock) {
        if (!loaded || ids.any { it <= 0L }) return@synchronized false
        val merged = (_queue.value + ids).distinct()
        if (merged == _queue.value) return@synchronized true
        updateStateLocked(merged)
    }

    private fun updateStateLocked(next: List<Long>): Boolean {
        if (!saveToDiskLocked(next)) return false
        _queue.value = next.toList()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        val atomicFile = AtomicFile(file)
        try {
            val parsed = json.decodeFromString<MarathonQueueStateFile>(
                atomicFile.readFully().toString(Charsets.UTF_8),
            )
            _queue.value = parsed.mangaIds.filter { it > 0L }.distinct()
            loaded = true
        } catch (e: java.io.FileNotFoundException) {
            if (!file.exists() && !File(file.path + ".bak").exists()) {
                loaded = true
            } else {
                Log.e("TakimiMarathonStore", "Cannot read marathon queue", e)
            }
        } catch (e: Exception) {
            Log.e("TakimiMarathonStore", "Cannot read marathon queue", e)
        }
    }

    private fun saveToDiskLocked(list: List<Long>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) {
            Log.e("TakimiMarathonStore", "Refusing to overwrite an unreadable queue")
            return false
        }
        val atomicFile = AtomicFile(file)
        try {
            val payload = json.encodeToString(MarathonQueueStateFile(mangaIds = list))
            val stream = atomicFile.startWrite()
            try {
                stream.write(payload.toByteArray(Charsets.UTF_8))
                atomicFile.finishWrite(stream)
            } catch (e: Exception) {
                atomicFile.failWrite(stream)
                throw e
            }
            return true
        } catch (e: Exception) {
            Log.e("TakimiMarathonStore", "Cannot save marathon queue", e)
            return false
        }
    }
}
