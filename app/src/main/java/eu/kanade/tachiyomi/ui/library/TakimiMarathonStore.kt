package eu.kanade.tachiyomi.ui.library

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.data.backup.restore.PortableRestoreBatch
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.LogPrivacy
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

    // KMK -->
    /** Null means the write failed. Zero means every valid title was already queued. */
    internal suspend fun enqueueAll(mangaIds: Collection<Long>): Int? = withIOContext {
        synchronized(lock) {
            if (!loaded) return@synchronized null
            val current = _queue.value
            val next = (current + mangaIds.filter { it > 0L }).distinct()
            if (updateStateLocked(next)) next.size - current.size else null
        }
    }

    internal suspend fun setQueued(id: Long, queued: Boolean): Boolean = withIOContext {
        synchronized(lock) {
            if (id <= 0L || !loaded) return@synchronized false
            val current = _queue.value
            if ((id in current) == queued) return@synchronized true
            updateStateLocked(if (queued) current + id else current - id)
        }
    }

    internal suspend fun move(id: Long, step: Int): Boolean = withIOContext {
        synchronized(lock) {
            val next = _queue.value.moveMarathonTitle(id, step) ?: return@synchronized false
            updateStateLocked(next)
        }
    }

    internal suspend fun clear(reviewed: List<Long>): Boolean = withIOContext {
        synchronized(lock) { _queue.value == reviewed && updateStateLocked(emptyList()) }
    }

    internal suspend fun finishTitle(id: Long, reviewed: List<Long>): Boolean = withIOContext {
        synchronized(lock) { _queue.value == reviewed && updateStateLocked(reviewed - id) }
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean): Boolean = synchronized(lock) {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return@synchronized false
        updateStateLocked(_queue.value.migrateMarathonTitle(fromId, toId, replace))
    }
    // KMK <--

    fun exportQueueStrict(): List<Long> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _queue.value.toList()
    }

    fun importQueueChecked(ids: List<Long>): Boolean = synchronized(lock) {
        if (!loaded || ids.any { it <= 0L }) return@synchronized false
        val merged = (_queue.value + ids).distinct()
        if (merged == _queue.value) return@synchronized true
        updateStateLocked(merged)
    }

    // KMK -->
    internal fun restoreWith(batch: PortableRestoreBatch, write: () -> Boolean): Boolean =
        batch.change(lock, { _queue.value }, ::updateStateLocked, write)
    // KMK <--

    private fun updateStateLocked(next: List<Long>): Boolean {
        if (!loaded) return false
        if (next == _queue.value) return true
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
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                _queue.value = emptyList()
                loaded = true
            } else {
                // KMK -->
                Log.e("TakimiMarathonStore", "Cannot read marathon queue [${LogPrivacy.failure(e)}]")
                // KMK <--
            }
        } catch (e: Exception) {
            // KMK -->
            Log.e("TakimiMarathonStore", "Cannot read marathon queue [${LogPrivacy.failure(e)}]")
            // KMK <--
        }
    }

    // KMK -->
    private fun saveToDiskLocked(list: List<Long>): Boolean {
        val atomic = AtomicFile(storageFile ?: return false)
        return try {
            val payload = json.encodeToString(MarathonQueueStateFile(list)).toByteArray(Charsets.UTF_8)
            // KMK -->
            atomic.writeVerified(payload)
            true
            // KMK <--
        } catch (e: CancellationException) {
            loaded = false
            throw e
        } catch (e: Exception) {
            loaded = false
            // KMK -->
            Log.e("TakimiMarathonStore", "Cannot verify marathon queue [${LogPrivacy.failure(e)}]")
            // KMK <--
            false
        }
    }
    // KMK <--
}
