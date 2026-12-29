package eu.kanade.tachiyomi.data.backup

import kotlinx.serialization.SerializationException

// KMK -->
/**
 * A compact chapter may take just 14 bytes on the wire and about 190 bytes once decoded.
 * Reserve space for strings, list slots and objects across all rows before decoding each one.
 * Inspect only direct fields. A chapter URL, notes or an unknown payload is opaque.
 */
internal class BackupObjectBudget(private var remaining: Long) {
    fun check(bytes: ByteArray, checkCancelled: () -> Unit) {
        if (bytes.size > remaining / 3L) throw BackupMemoryLimitException()
        remaining -= bytes.size
        val cursor = Cursor(bytes, checkCancelled)
        cursor.fields(bytes.size) { tag, end ->
            if (tag == 1) {
                remaining -= 512L
                cursor.fields(end) { field, _ ->
                    remaining -= when (field) {
                        16 -> 256L // chapters
                        18, 600 -> 384L // tracking and merged references
                        9004, 9005 -> 128L // category and tracker revisions
                        104 -> 128L // history
                        7, 108 -> 64L // genres and excluded scanlators
                        else -> 0L
                    }
                    if (remaining < 0L) throw BackupMemoryLimitException()
                }
            } else if (tag == 2 || tag in 101..106 || tag == 600 || tag == 610 || tag == 611) {
                remaining -= 256L
            }
            if (remaining < 0L) throw BackupMemoryLimitException()
        }
    }

    private class Cursor(val bytes: ByteArray, val checkCancelled: () -> Unit) {
        var position = 0
        var count = 0

        private fun invalid(): Nothing = throw SerializationException("Invalid backup field")

        fun varint(limit: Int): Long {
            var value = 0L
            for (shift in 0..63 step 7) {
                if (position >= limit) invalid()
                val byte = bytes[position++].toInt() and 255
                value = value or ((byte and 127).toLong() shl shift)
                if (byte < 128) return value
            }
            invalid()
        }

        inline fun fields(limit: Int, inspect: (number: Int, end: Int) -> Unit) {
            while (position < limit) {
                if (++count % 1024 == 0) checkCancelled()
                val tag = varint(limit)
                if (tag !in 8L..0xffff_ffffL) invalid()
                when (tag.toInt() and 7) {
                    0 -> varint(limit)
                    1 -> position += 8
                    2 -> {
                        val length = varint(limit)
                        if (length !in 0L..(limit - position).toLong()) invalid()
                        val end = position + length.toInt()
                        inspect(tag.toInt() ushr 3, end)
                        position = end
                    }
                    5 -> position += 4
                    else -> invalid()
                }
            }
            if (position != limit) invalid()
        }
    }
}
// KMK <--
