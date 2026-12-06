package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.BufferedSource
import java.io.File
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class BannerHashEntry(
    val hash: Long,
    val label: String = "",
    val addedAtMillis: Long = System.currentTimeMillis(),
)

@Serializable
private data class BannerFilterStateFile(
    val entries: List<BannerHashEntry> = emptyList(),
)

object TakimiBannerFilterStore {
    const val ENABLED_PREF_KEY = "takimisu_banner_filter_enabled_v1"
    private const val FILE_NAME = "takimisu_banner_hashes.json"
    private const val MAX_HAMMING_DISTANCE = 6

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

    private val recentPageHashes = ConcurrentHashMap<String, Long>()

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
                hash
            } finally {
                if (small !== bmp && !small.isRecycled) small.recycle()
            }
        }.getOrNull()
    }

    fun computeDHash(source: BufferedSource): Long? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(source.peek().inputStream(), null, bounds)
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w < 40 || h < 40) return null

            var sample = 1
            while ((w / (sample * 2)) >= 36 && (h / (sample * 2)) >= 36) {
                sample *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = BitmapFactory.decodeStream(source.peek().inputStream(), null, opts) ?: return null
            try {
                computeDHashFromBitmap(decoded)
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        }.getOrNull()
    }

    fun rememberPageHash(chapterId: Long, pageIndex: Int, hash: Long) {
        if (chapterId <= 0L || pageIndex < 0) return
        if (recentPageHashes.size > 120) {
            recentPageHashes.clear()
        }
        recentPageHashes["${chapterId}_${pageIndex}"] = hash
    }

    fun getRememberedHash(chapterId: Long, pageIndex: Int): Long? {
        if (chapterId <= 0L || pageIndex < 0) return null
        return recentPageHashes["${chapterId}_${pageIndex}"]
    }

    fun isBlocked(hash: Long): Boolean {
        val arr = blockedHashes
        for (h in arr) {
            if (java.lang.Long.bitCount(h xor hash) <= MAX_HAMMING_DISTANCE) {
                return true
            }
        }
        return false
    }

    fun addBannerHash(hash: Long, label: String = ""): Boolean {
        synchronized(lock) {
            if (_entries.value.any { java.lang.Long.bitCount(it.hash xor hash) <= 2 }) {
                return false
            }
            val entry = BannerHashEntry(
                hash = hash,
                label = label.trim().take(60),
                addedAtMillis = System.currentTimeMillis(),
            )
            updateStateLocked(_entries.value + entry)
            return true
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

    fun importEntries(entries: List<BannerHashEntry>) {
        if (entries.isEmpty()) return
        synchronized(lock) {
            val existing = _entries.value.toMutableList()
            var changed = false
            for (entry in entries) {
                val idx = existing.indexOfFirst { it.hash == entry.hash }
                if (idx < 0) {
                    existing += entry.copy(label = entry.label.trim().take(60))
                    changed = true
                } else if (existing[idx].label.isBlank() && entry.label.isNotBlank()) {
                    existing[idx] = existing[idx].copy(label = entry.label.trim().take(60))
                    changed = true
                }
            }
            if (changed) {
                updateStateLocked(existing)
            }
        }
    }

    fun exportHashes(): List<Long> = _entries.value.map { it.hash }

    fun importHashes(hashes: List<Long>) {
        if (hashes.isEmpty()) return
        synchronized(lock) {
            val existing = _entries.value.toMutableList()
            var changed = false
            for (h in hashes) {
                if (existing.none { it.hash == h }) {
                    existing += BannerHashEntry(hash = h, label = "Из бэкапа")
                    changed = true
                }
            }
            if (changed) {
                updateStateLocked(existing)
            }
        }
    }

    private fun updateStateLocked(next: List<BannerHashEntry>) {
        _entries.value = next
        blockedHashes = next.map { it.hash }.toLongArray()
        saveToDiskLocked(next)
    }

    private fun loadFromDiskLocked() {
        loaded = true
        val file = storageFile ?: return
        if (!file.exists()) return
        val parsed = runCatching {
            json.decodeFromString<BannerFilterStateFile>(file.readText(Charsets.UTF_8))
        }.getOrNull() ?: return
        _entries.value = parsed.entries
        blockedHashes = parsed.entries.map { it.hash }.toLongArray()
    }

    private fun saveToDiskLocked(list: List<BannerHashEntry>) {
        val file = storageFile ?: return
        runCatching {
            val payload = json.encodeToString(BannerFilterStateFile(entries = list))
            val tmp = File(file.parentFile, "$FILE_NAME.tmp")
            tmp.writeText(payload, Charsets.UTF_8)
            if (!tmp.renameTo(file)) {
                file.writeText(payload, Charsets.UTF_8)
                tmp.delete()
            }
        }
    }
}