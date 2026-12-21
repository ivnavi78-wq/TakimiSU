package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.ForwardingSource
import okio.Source
import okio.buffer
import okio.gzip
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.zip.GZIPOutputStream

// KMK -->
@OptIn(ExperimentalSerializationApi::class)
class NativeBackupReaderTest {
    private fun wire(payload: Backup) = ProtoBuf.encodeToByteArray(Backup.serializer(), payload)

    private fun title(id: Int, notes: String = "") = wire(
        Backup(
            listOf(
                BackupManga(
                    1,
                    "/series/$id",
                    chapters = listOf(BackupChapter("/chapter", "第$id 話", bookmark = true, lastPageRead = 7)),
                    notes = notes,
                ),
            ),
        ),
    )

    private val metadata = wire(Backup(emptyList(), backupCategories = listOf(BackupCategory("本", 1))))

    @Test
    fun matchesWholeCodecAcrossFieldOrderLengthsAndUnknownFields() {
        val unknown = byteArrayOf(0x78, 1)
        val large = title(2, "а".repeat(12_000))
        val first = title(1)
        for (bytes in listOf(
            metadata,
            first,
            large,
            first + large + metadata,
            first + metadata + large,
            metadata + first + large,
            unknown + first,
            first + unknown + large + metadata,
            first + large + unknown,
        )) {
            val expected = wire(ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes))
            for (staged in listOf(null, bytes.size.toLong())) {
                val source = object : ForwardingSource(Buffer().write(bytes)) {
                    override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(3, byteCount))
                }
                val decoded = source.buffer().use { NativeBackupReader.decode(it, ProtoBuf, bytes.size.toLong(), staged) }
                assertArrayEquals(expected, wire(decoded))
            }
        }
    }

    @Test
    fun enforcesOneBudgetAcrossTitlesAndMetadataAndChecksThePrivateLength() {
        val first = title(1)
        for (bytes in listOf(first + title(2), first + metadata)) {
            val size = bytes.size.toLong()
            assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(bytes), ProtoBuf, size - 1) }
            assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(bytes), ProtoBuf, stagedSize = size - 1) }
            assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(bytes), ProtoBuf, stagedSize = size + 1) }
            assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(first), ProtoBuf, stagedSize = size) }
        }
        assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer(), ProtoBuf) }
        val stalled = object : ForwardingSource(Buffer()) {
            override fun read(sink: Buffer, byteCount: Long) = 0L
        }
        assertThrows(IOException::class.java) { stalled.buffer().use { NativeBackupReader.decode(it, ProtoBuf) } }
        assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(first), ProtoBuf, stagedSize = 0L) }
        val huge = byteArrayOf(10, -1, -1, -1, -1, 7)
        assertThrows(IOException::class.java) { NativeBackupReader.decode(Buffer().write(huge), ProtoBuf) }
    }

    @Test
    fun malformedOrInterruptedReadCannotPublishAPrefixOrPoisonTheNextAttempt() {
        val first = title(1)
        val second = title(2, "a".repeat(24_000))
        val both = first + second
        assertThrows(SerializationException::class.java) {
            NativeBackupReader.decode(Buffer().write(both.copyOf(both.lastIndex)), ProtoBuf)
        }
        val broken = object : ForwardingSource(Buffer().write(both)) {
            var calls = 0
            override fun read(sink: Buffer, byteCount: Long): Long {
                if (calls++ > 0) throw IOException("Interrupted provider")
                return super.read(sink, first.size.toLong())
            }
        }
        assertThrows(IOException::class.java) { broken.buffer().use { NativeBackupReader.decode(it, ProtoBuf) } }
        for (size in listOf(null, both.size.toLong())) {
            var checks = 0
            assertThrows(CancellationException::class.java) {
                NativeBackupReader.decode(Buffer().write(both), ProtoBuf, stagedSize = size) {
                    if (++checks == 6) throw CancellationException("Interrupted")
                }
            }
            assertArrayEquals(both, wire(NativeBackupReader.decode(Buffer().write(both), ProtoBuf, stagedSize = size)))
        }
    }

    @Test
    fun rejectsInvalidGzipTrailerEvenAfterTheLastTitle() {
        val bytes = title(1) + title(2)
        val compressed = ByteArrayOutputStream().also { output ->
            GZIPOutputStream(output).use { it.write(bytes) }
        }.toByteArray()
        fun read(data: ByteArray): Backup {
            val source: Source = Buffer().write(data)
            return source.gzip().buffer().use { NativeBackupReader.decode(it, ProtoBuf, bytes.size.toLong()) }
        }
        assertArrayEquals(bytes, wire(read(compressed)))
        assertThrows(IOException::class.java) { read(compressed.copyOf(compressed.lastIndex)) }
        assertThrows(IOException::class.java) { read(compressed + byteArrayOf(1)) }
        compressed[compressed.lastIndex] = (compressed.last().toInt() xor 1).toByte()
        assertThrows(IOException::class.java) { read(compressed) }
    }
}
// KMK <--
