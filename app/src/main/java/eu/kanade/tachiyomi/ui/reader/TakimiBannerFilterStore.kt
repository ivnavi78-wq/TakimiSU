package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import android.util.Log
import eu.kanade.tachiyomi.data.backup.restore.PortableRestoreBatch
import eu.kanade.tachiyomi.util.storage.writeVerified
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
import tachiyomi.core.common.util.system.ImageUtil
import java.io.File
import java.io.InputStream

@Serializable
private data class BannerFilterStateFile(
    val entries: List<BannerHashEntry> = emptyList(),
)

object TakimiBannerFilterStore {
    const val ENABLED_PREF_KEY = "takimisu_banner_filter_enabled_v1"
    private const val FILE_NAME = "takimisu_banner_hashes.json"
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

    private fun computeDHashFromBitmap(bmp: Bitmap): Long? {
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

    /** Consumes the supplied source. Display callers must pass a peek. */
    fun computeDHash(source: BufferedSource): Long? {
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            if (w < 40 || h < 40) return null

            var sample = 1
            while ((w / (sample * 2)) >= 40 && (h / (sample * 2)) >= 40) {
                sample *= 2
            }

            while ((w.toLong() / sample) * (h.toLong() / sample) > 1_000_000L) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decoded = source.inputStream().use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            try {
                computeDHashFromBitmap(decoded)
            } finally {
                if (!decoded.isRecycled) decoded.recycle()
            }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull()
    }

    // KMK -->
    fun isBlocked(source: BufferedSource, group: String?, index: Int, total: Int): Boolean {
        if (!loaded) return false
        val rules = entries.value
        val edge = isBannerEdge(index, total)
        // Do not decode an entire page for another group or an edge-only rule in the middle.
        if (rules.none { it.appliesTo(group, edge) }) return false
        val hash = source.peek().use { computeDHash(it) } ?: return false
        return loaded && entries.value.any { it.appliesTo(group, edge) && it.matchesHash(hash) }
    }

    internal fun pageHash(stream: () -> InputStream): Long? = try {
        stream().source().buffer().use {
            if (ImageUtil.pageKind(it) == ImageUtil.PageKind.STATIC) computeDHash(it) else null
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private fun edit(next: List<BannerHashEntry>): BannerEdit =
        if (updateStateLocked(next)) BannerEdit.SAVED else BannerEdit.FAILED

    internal fun addRule(rule: BannerHashEntry): BannerEdit = synchronized(lock) {
        if (!loaded) return BannerEdit.FAILED
        val clean = rule.copy(label = rule.label.trim().take(60), scanlator = rule.scanlator.trim())
        if (entries.value.any { it.covers(clean) }) return BannerEdit.ALREADY_COVERED
        edit(entries.value + clean)
    }

    internal fun removeRule(selected: BannerHashEntry): BannerEdit = synchronized(lock) {
        val remaining = entries.value.withoutRule(selected) ?: return BannerEdit.STALE
        edit(remaining)
    }

    internal fun clearRules(reviewed: List<BannerHashEntry>): BannerEdit = synchronized(lock) {
        if (entries.value != reviewed) return BannerEdit.STALE
        edit(emptyList())
    }
    // KMK <--

    fun exportEntriesStrict(): List<BannerHashEntry> = synchronized(lock) {
        check(loaded) { "Backup store unavailable" }
        _entries.value.toList()
    }

    fun importEntriesChecked(entries: List<BannerHashEntry>): Boolean {
        return synchronized(lock) {
            if (!loaded) return@synchronized false
            val existing = _entries.value.toMutableList()
            var changed = false
            for (entry in entries) {
                val cleanScan = entry.scanlator.trim()
                val idx = existing.indexOfFirst {
                    it.hash == entry.hash &&
                        it.scanlator.trim().equals(cleanScan, ignoreCase = true) &&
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

    // KMK -->
    internal fun restoreWith(batch: PortableRestoreBatch, write: () -> Boolean): Boolean =
        batch.change(lock, { _entries.value }, ::updateStateLocked, write)
    // KMK <--

    private fun updateStateLocked(next: List<BannerHashEntry>): Boolean {
        if (!saveToDiskLocked(next)) return false
        _entries.value = next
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
        loaded = true
    }

    private fun saveToDiskLocked(list: List<BannerHashEntry>): Boolean {
        val file = storageFile ?: return false
        if (!loaded) return false
        return try {
            val payload = json.encodeToString(BannerFilterStateFile(entries = list)).toByteArray(Charsets.UTF_8)
            val atomic = AtomicFile(file)
            // KMK -->
            atomic.writeVerified(payload)
            true
            // KMK <--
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
