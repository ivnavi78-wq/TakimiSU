package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.BufferedSource
import java.io.IOException

// KMK -->
/** Native writers put repeated manga fields before metadata. Keep only one encoded field at a time. */
internal object NativeBackupReader {
    fun decode(
        source: BufferedSource,
        parser: ProtoBuf,
        maxBytes: Long = BoundedBackupPayload.MAX_BYTES,
        stagedSize: Long? = null,
        checkCancelled: () -> Unit = {},
    ): Backup {
        require(maxBytes in 1..BoundedBackupPayload.MAX_BYTES)
        if (stagedSize != null && stagedSize !in 1L..maxBytes) throw IOException("Invalid staged backup size")
        val entries = ArrayList<BackupManga>()
        var remaining = stagedSize ?: maxBytes
        while (true) {
            checkCancelled()
            // This EOF probe also checks the gzip trailer before any result can escape.
            if (source.exhausted()) {
                checkCancelled()
                if (stagedSize != null && remaining != 0L) throw IOException("Incomplete staged backup")
                if (entries.isEmpty()) throw IOException("Empty backup payload")
                return Backup(backupManga = entries)
            }
            if (source.buffer.size == 0L) throw IOException("Backup stream made no progress")
            if (remaining == 0L) throw IOException("Backup exceeds decoded size limit")
            val length = mangaFieldLength(source)
            if (length == null) {
                // Do not reinterpret unknown or interleaved fields. The existing parser owns the entire tail.
                val tail = if (stagedSize == null) {
                    BoundedBackupPayload.read(source, remaining, checkCancelled)
                } else {
                    BoundedBackupPayload.readStaged(source, remaining, checkCancelled)
                }
                val backup = parser.decodeFromByteArray(Backup.serializer(), tail)
                checkCancelled()
                if (entries.isEmpty()) return backup
                entries.addAll(backup.backupManga)
                return backup.copy(backupManga = entries)
            }
            if (length > remaining) throw IOException("Backup exceeds decoded size limit")
            val bytes = if (stagedSize != null) {
                BoundedBackupPayload.readStagedSegment(source, length, checkCancelled)
            } else {
                val field = Buffer()
                while (field.size < length) {
                    checkCancelled()
                    // Do not preallocate an untrusted provider's declared length.
                    val n = source.read(field, minOf(8192L, length - field.size))
                    if (n == -1L) throw SerializationException("Truncated manga field")
                    if (n == 0L) throw IOException("Backup stream made no progress")
                }
                field.readByteArray()
            }
            remaining -= length
            checkCancelled()
            val row = parser.decodeFromByteArray(Backup.serializer(), bytes)
            entries.add(row.backupManga.singleOrNull() ?: throw SerializationException("Invalid manga field"))
        }
    }

    /** Inspect only canonical protobuf tag 1, wire type 2. Never consume bytes on fallback. */
    private fun mangaFieldLength(source: BufferedSource): Long? {
        if (source.buffer[0L].toInt() != 0x0a) return null
        var size = 0L
        for (index in 0..4) {
            val header = index + 2L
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
