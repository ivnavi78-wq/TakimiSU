package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.BufferedSource
import okio.buffer
import okio.source
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class BannerHashEntry(
    val hash: Long,
    val label: String = "",
    val addedAtMillis: Long = System.currentTimeMillis(),
    val scanlator: String = "",
    val edgeOnly: Boolean = false,
)

@Serializable
private data class BannerFilterStateFile(
    val entries: List<BannerHashEntry> = emptyList(),
)

object TakimiBannerFilterStore {
    const val ENABLED_PREF_KEY = "takimisu_banner_filter_enabled_v1"
    private const val FILE_NAME = "takimisu_banner_hashes.json"
    private const val MAX_HAMMING_DISTANCE = 0
    private const val MAX_HAMMING_DISTANCE_SCANLATOR = 3

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val lock = Any()

    @Volatile
    private var storageFile: File? = null

    @Volatile
    private var loaded = false

    private val _entries = MutableStateFlow<List<BannerHashEntry>>(emptyList())
    val entries: StateFlow<List<BannerHashEntry>> = _entries.asStateFlow()

    @Volatile
    private var blockedHashes: LongArray = LongArray(0)

    @Volatile
    private var blockedEntries: List<BannerHashEntry> = emptyList()

    private val recentPageHashes = LruCache<String, Long>(200)
    private val recentPageStreams = LruCache<String, () -> InputStream>(20)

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

    fun hasBlockedHashes(): Boolean = blockedHashes.isNotEmpty()

    fun computeDHashFromBitmap(bmp: Bitmap): Long? {
        if (bmp.isRecycled || bmp.width < 40 || bmp.height < 40) return null
        return runCatching {
            val small = Bitmap.createScaledBitmap(bmp, 9, 8, true)
            try {
                val pixels = IntArray(9 * 8)
                small.getPixels(pixels, 0, 9, 0, 0, 9, 8)
                val luma = IntArray(9 * 8)
                var minL = 255
                var maxL = 0
                for (i in pixels.indices) {
                    val c = pixels[i]
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    val y = (r * 77 + g * 150 + b * 29) shr 8
                    luma[i] = y
                    if (y < minL) minL = y
                    if (y > maxL) maxL = y
                }
                if (maxL - minL < 24) return null

                var hash = 0L
                var bit = 0
                for (row in 0 until 8) {
                    val base = row * 9
                    for (col in 0 until 8) {
                        if (luma[base + col] > luma[base + col + 1]) {
                            hash = hash or (1L shl bit)
                        }
                        bit++
                    }
                }
                if (java.lang.Long.bitCount(hash) !in 8..56) null else hash
            } finally {
                if (small !== bmp && !small.isRecycled) small.recycle()
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    fun computeDHash(source: BufferedSource): Long? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w < 40 || h < 40) return null

            var sample = 1
            while ((w / (sample * 2)) >= 36 && (h / (sample * 2)) >= 36) {
                sample *= 2
            }

            while ((w.toLong() / sample) * (h.toLong() / sample) > 1_000_000L) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            try {
                computeDHashFromBitmap(decoded)
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    fun rememberPageHash(chapterId: Long, pageIndex: Int, hash: Long) {
        if (chapterId <= 0L || pageIndex < 0) return
        recentPageHashes.put("${chapterId}_$pageIndex", hash)
    }

    fun getRememberedHash(chapterId: Long, pageIndex: Int): Long? {
        if (chapterId <= 0L || pageIndex < 0) return null
        return recentPageHashes.get("${chapterId}_$pageIndex")
    }

    fun clearRecentPageStreams() {
        synchronized(lock) {
            recentPageStreams.evictAll()
            recentPageHashes.evictAll()
        }
    }

    fun rememberPageStream(chapterId: Long, pageIndex: Int, streamFn: () -> InputStream) {
        if (chapterId <= 0L || pageIndex < 0) return
        synchronized(lock) {
            val key = "${chapterId}_$pageIndex"
            if (recentPageStreams.get(key) !== streamFn) recentPageHashes.remove(key)
            recentPageStreams.put(key, streamFn)
        }
    }

    fun getOrComputePageHash(chapterId: Long, pageIndex: Int): Long? {
        if (chapterId <= 0L || pageIndex < 0) return null
        val key = "${chapterId}_$pageIndex"
        val streamFn = recentPageStreams.get(key) ?: return null
        val computed = runCatching {
            streamFn().source().buffer().use { src -> computeDHash(src) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return null
        synchronized(lock) {
            if (recentPageStreams.get(key) !== streamFn) return null
            recentPageHashes.put(key, computed)
        }
        return computed
    }

    private fun normScanlator(raw: String?): String = raw?.trim()?.lowercase().orEmpty()

    fun isBlocked(
        hash: Long,
        scanlator: String? = null,
        pageIndex: Int = -1,
        totalPages: Int = -1,
    ): Boolean {
        val list = blockedEntries
        if (!loaded || list.isEmpty()) return false
        val chScan = normScanlator(scanlator)
        val isEdgePage = pageIndex >= 0 && totalPages > 0 && pageIndex < totalPages &&
            (pageIndex <= 1 || pageIndex >= totalPages - 2)
        for (entry in list) {
            if (entry.edgeOnly && !isEdgePage) continue
            val entryScan = normScanlator(entry.scanlator)
            val dist = java.lang.Long.bitCount(entry.hash xor hash)
            if (entryScan.isNotEmpty()) {
                val scanMatch = chScan.isNotEmpty() && chScan == entryScan
                if (scanMatch && dist <= MAX_HAMMING_DISTANCE_SCANLATOR) {
                    return true
                }
            } else if (dist <= MAX_HAMMING_DISTANCE) {
                return true
            }
        }
        return false
    }

    fun addBannerHash(
        hash: Long,
        label: String = "",
        scanlator: String = "",
        edgeOnly: Boolean = false,
    ): Boolean {
        val cleanScan = scanlator.trim().take(60)
        val normNew = normScanlator(cleanScan)
        synchronized(lock) {
            val alreadyExists = _entries.value.any {
                java.lang.Long.bitCount(it.hash xor hash) <= 2 &&
                    normScanlator(it.scanlator) == normNew &&
                    it.edgeOnly == edgeOnly
            }
            if (alreadyExists) {
                return false
            }
            val entry = BannerHashEntry(
                hash = hash,
                label = label.trim().take(60),
                addedAtMillis = System.currentTimeMillis(),
                scanlator = cleanScan,
                edgeOnly = edgeOnly,
            )
            return updateStateLocked(_entries.value + entry)
        }
    }

    fun removeBannerHash(hash: Long) {
        synchronized(lock) {
            val next = _entries.value.filterNot { it.hash == hash }
            if (next.size != _entries.value.size) {
                updateStateLocked(next)
            }
        }
    }

    fun clearAll() {
        synchronized(lock) {
            if (_entries.value.isNotEmpty()) {
                updateStateLocked(emptyList())
            }
        }
    }

    fun exportEntries(): List<BannerHashEntry> = _entries.value

    fun exportEntriesStrict(): List<BannerHashEntry> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _entries.value.toList()
    }

    fun importEntries(entries: List<BannerHashEntry>) {
        importEntriesChecked(entries)
    }

    fun importEntriesChecked(entries: List<BannerHashEntry>): Boolean {
        return synchronized(lock) {
            if (!loaded) return@synchronized false
            val existing = _entries.value.toMutableList()
            var changed = false
            for (entry in entries) {
                val cleanScan = entry.scanlator.trim().take(60)
                val idx = existing.indexOfFirst {
                    it.hash == entry.hash &&
                        normScanlator(it.scanlator) == normScanlator(cleanScan) &&
                        it.edgeOnly == entry.edgeOnly
                }
                if (idx < 0) {
                    existing += entry.copy(
                        label = entry.label.trim().take(60),
                        scanlator = cleanScan,
                    )
                    changed = true
                } else if (existing[idx].label.isBlank() && entry.label.isNotBlank()) {
                    existing[idx] = existing[idx].copy(label = entry.label.trim().take(60))
                    changed = true
                }
            }
            if (changed) updateStateLocked(existing) else true
        }
    }

    fun exportHashes(): List<Long> = _entries.value.map { it.hash }

    fun importHashes(hashes: List<Long>) {
        importHashesChecked(hashes)
    }

    fun importHashesChecked(hashes: List<Long>): Boolean {
        return synchronized(lock) {
            if (!loaded) return@synchronized false
            val existing = _entries.value.toMutableList()
            var changed = false
            for (h in hashes) {
                if (existing.none { it.hash == h }) {
                    existing += BannerHashEntry(hash = h, label = "Из бэкапа")
                    changed = true
                }
            }
            if (changed) updateStateLocked(existing) else true
        }
    }

    private fun updateStateLocked(next: List<BannerHashEntry>): Boolean {
        if (!saveToDiskLocked(next)) return false
        _entries.value = next
        blockedEntries = next
        blockedHashes = next.map { it.hash }.toLongArray()
        return true
    }

    private fun loadFromDiskLocked() {
        val file = storageFile ?: return
        val atomic = AtomicFile(file)
        val parsed = try {
            json.decodeFromString<BannerFilterStateFile>(atomic.readFully().toString(Charsets.UTF_8))
        } catch (e: java.io.FileNotFoundException) {
            val names = file.parentFile?.list()
            if (names != null && names.none { it == file.name || it == file.name + ".bak" || it == file.name + ".new" }) {
                _entries.value = emptyList()
                blockedEntries = emptyList()
                blockedHashes = LongArray(0)
                loaded = true
            } else {
                Log.e("TakimiBannerFilter", "Cannot load banner hashes")
            }
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e("TakimiBannerFilter", "Cannot load banner hashes")
            return
        }
        _entries.value = parsed.entries
        blockedEntries = parsed.entries
        blockedHashes = parsed.entries.map { it.hash }.toLongArray()
        loaded = true
    }

    private fun saveToDiskLocked(list: List<BannerHashEntry>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        return try {
            val payload = json.encodeToString(BannerFilterStateFile(entries = list)).toByteArray(Charsets.UTF_8)
            val atomic = AtomicFile(file)
            val verified = eu.kanade.tachiyomi.util.storage.VerifiedPayloadWriter.write(
                payload,
                atomic::startWrite,
                atomic::finishWrite,
                atomic::failWrite,
                atomic::readFully,
            )
            if (!verified) loaded = false
            verified
        } catch (e: CancellationException) {
            loaded = false
            throw e
        } catch (e: Exception) {
            loaded = false
            Log.e("TakimiBannerFilter", "Cannot save banner hashes")
            false
        }
    }
}
