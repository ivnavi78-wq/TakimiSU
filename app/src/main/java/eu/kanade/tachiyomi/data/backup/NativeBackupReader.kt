package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.BufferedSource
import java.io.IOException

// KMK -->
internal class BackupMemoryLimitException : IOException("Insufficient heap for backup field")

/** Read repeated native fields individually, even when older writers put metadata first. */
internal object NativeBackupReader {
    fun decode(
        source: BufferedSource,
        parser: ProtoBuf,
        maxBytes: Long = BoundedBackupPayload.MAX_BYTES,
        stagedSize: Long? = null,
        heapBudgetBytes: Long = Runtime.getRuntime().run { maxMemory() - (totalMemory() - freeMemory()) },
        checkCancelled: () -> Unit = {},
    ): Backup {
        require(maxBytes in 1..BoundedBackupPayload.MAX_BYTES)
        if (stagedSize != null && stagedSize !in 1L..maxBytes) throw IOException("Invalid staged backup size")
        // A single very long string still needs its encoded bytes, decoded string storage
        // and temporary codec storage. Provider input also accumulates a segmented buffer.
        // Limit individual fields, so a large archive of ordinary rows can still stream.
        val fieldBudget = heapBudgetBytes / if (stagedSize == null) 4L else 3L
        if (fieldBudget <= 0L) throw BackupMemoryLimitException()
        val objects = BackupObjectBudget(heapBudgetBytes)
        val fields = Fields()
        var remaining = stagedSize ?: maxBytes
        while (true) {
            checkCancelled()
            // This EOF probe also checks the gzip trailer before any result can escape.
            if (source.exhausted()) {
                checkCancelled()
                if (stagedSize != null && remaining != 0L) throw IOException("Incomplete staged backup")
                if (remaining == (stagedSize ?: maxBytes)) throw IOException("Empty backup payload")
                return fields.finish()
            }
            if (source.buffer.size == 0L) throw IOException("Backup stream made no progress")
            if (remaining == 0L) throw IOException("Backup exceeds decoded size limit")
            val length = fieldLength(source)
            if (length == null) {
                // Delegate non-canonical encodings to the original parser without consuming them.
                val tail = if (stagedSize == null) {
                    BoundedBackupPayload.read(source, minOf(remaining, fieldBudget), checkCancelled)
                } else {
                    if (remaining > fieldBudget) throw BackupMemoryLimitException()
                    BoundedBackupPayload.readStaged(source, remaining, checkCancelled)
                }
                objects.check(tail, checkCancelled)
                val backup = parser.decodeFromByteArray(Backup.serializer(), tail)
                checkCancelled()
                return fields.finish(backup)
            }
            if (length > remaining) throw IOException("Backup exceeds decoded size limit")
            if (length > fieldBudget) throw BackupMemoryLimitException()
            val bytes = if (stagedSize != null) {
                BoundedBackupPayload.readStagedSegment(source, length, checkCancelled)
            } else {
                val field = Buffer()
                while (field.size < length) {
                    checkCancelled()
                    // Do not preallocate an untrusted provider's declared length.
                    val n = source.read(field, minOf(8192L, length - field.size))
                    if (n == -1L) throw SerializationException("Truncated backup field")
                    if (n == 0L) throw IOException("Backup stream made no progress")
                }
                field.readByteArray()
            }
            remaining -= length
            checkCancelled()
            objects.check(bytes, checkCancelled)
            fields.append(parser.decodeFromByteArray(Backup.serializer(), bytes))
        }
    }

    private class Fields {
        private val manga = ArrayList<BackupManga>()
        private val categories = ArrayList<BackupCategory>()
        private val removals = ArrayList<BackupCategoryRemoval>()
        private val sources = ArrayList<BackupSource>()
        private val preferences = ArrayList<BackupPreference>()
        private val sourcePreferences = ArrayList<BackupSourcePreferences>()
        private val extensionStores = ArrayList<BackupExtensionStore>()
        private val searches = ArrayList<BackupSavedSearch>()
        private val feeds = ArrayList<BackupFeed>()

        fun append(row: Backup) {
            if (row.backupManga.isNotEmpty()) manga.addAll(row.backupManga)
            if (row.backupCategories.isNotEmpty()) categories.addAll(row.backupCategories)
            if (row.categoryRemovals.isNotEmpty()) removals.addAll(row.categoryRemovals)
            if (row.backupSources.isNotEmpty()) sources.addAll(row.backupSources)
            if (row.backupPreferences.isNotEmpty()) preferences.addAll(row.backupPreferences)
            if (row.backupSourcePreferences.isNotEmpty()) sourcePreferences.addAll(row.backupSourcePreferences)
            if (row.backupExtensionStores.isNotEmpty()) extensionStores.addAll(row.backupExtensionStores)
            if (row.backupSavedSearches.isNotEmpty()) searches.addAll(row.backupSavedSearches)
            if (row.backupFeeds.isNotEmpty()) feeds.addAll(row.backupFeeds)
        }

        fun finish(tail: Backup = Backup(emptyList())): Backup {
            append(tail)
            return tail.copy(
                backupManga = manga,
                backupCategories = categories,
                categoryRemovals = removals,
                backupSources = sources,
                backupPreferences = preferences,
                backupSourcePreferences = sourcePreferences,
                backupExtensionStores = extensionStores,
                backupSavedSearches = searches,
                backupFeeds = feeds,
            )
        }
    }

    /** Every native section is repeated. Give unknown fields to the same parser one at a time
     * so an obsolete metadata tag cannot force the whole remaining library into a single array.
     */
    private fun fieldLength(source: BufferedSource): Long? {
        val first = source.buffer[0L].toInt() and 0xff
        val tagBytes = if (first < 0x80) 1L else 2L
        val tag = if (tagBytes == 1L) {
            first
        } else {
            if (!source.request(2L)) return null
            val second = source.buffer[1L].toInt()
            if (second !in 1..127) return null
            (first and 0x7f) or (second shl 7)
        }
        if (tag ushr 3 == 0) return null
        when (tag and 7) {
            0 -> {
                for (index in 0..9) {
                    val end = tagBytes + index + 1L
                    if (!source.request(end)) return null
                    if (source.buffer[end - 1] >= 0) return end
                }
                return null
            }
            1 -> return tagBytes + 8L
            2 -> Unit
            5 -> return tagBytes + 4L
            else -> return null
        }
        var size = 0L
        for (index in 0..4) {
            val header = tagBytes + index + 1L
            if (!source.request(header)) return null
            val byte = source.buffer[header - 1].toInt() and 0xff
            size = size or ((byte and 0x7f).toLong() shl (7 * index))
            if (byte < 0x80) {
                if (index > 0 && byte == 0) return null
                return header + size
            }
        }
        return null
    }
}
// KMK <--
