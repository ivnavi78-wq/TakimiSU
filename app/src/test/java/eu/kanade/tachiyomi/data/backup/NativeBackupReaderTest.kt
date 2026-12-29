package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupCategoryRemoval
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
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
    fun streamsMetadataBeforeAndBetweenMangaWithoutLosingSectionsOrSkippingTheBudget() {
        val search = BackupSavedSearch("search", "q", "[]", 42)
        val preference = BackupPreference("key", StringPreferenceValue("value"))
        val sections = wire(
            Backup(
                emptyList(),
                backupSources = listOf(BackupSource("source", 42)),
                backupPreferences = listOf(preference),
                backupSourcePreferences = listOf(BackupSourcePreferences("42", listOf(preference))),
                backupExtensionStores = listOf(BackupExtensionStore("url", "store", null, "key", "site", null, null, null)),
                backupSavedSearches = listOf(search),
                backupFeeds = listOf(BackupFeed(42, true, search)),
                backupCategories = listOf(BackupCategory("Shelf", 5, 9, syncKey = "a".repeat(32), revision = 4)),
                categoryRemovals = listOf(BackupCategoryRemoval("b".repeat(32), 8)),
            ),
        )
        val first = title(1, "a".repeat(20_000))
        val last = title(2, "b".repeat(30_000))
        for (bytes in listOf(sections + first + metadata + last + sections, metadata + sections + byteArrayOf(0x78, 1) + last)) {
            val expected = wire(ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes))
            for (staged in listOf(null, bytes.size.toLong())) {
                val source = object : ForwardingSource(Buffer().write(bytes)) {
                    override fun read(sink: Buffer, byteCount: Long) = super.read(sink, minOf(1L, byteCount))
                }
                val decoded = source.buffer().use { NativeBackupReader.decode(it, ProtoBuf, bytes.size.toLong(), staged) }
                assertArrayEquals(expected, wire(decoded))
            }
            assertThrows(IOException::class.java) {
                NativeBackupReader.decode(Buffer().write(bytes), ProtoBuf, bytes.size - 1L)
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
    fun rejectsAnOversizedRecordBeforeReadingItsBodyButStreamsOlderMetadataFirstArchives() {
        // A four-byte length for a single field ending exactly at the decoded limit.
        val limit = BoundedBackupPayload.MAX_BYTES
        val header = byteArrayOf(10, -5, -1, -1, 63)
        for (size in listOf(null, limit)) {
            val input = Buffer().write(header)
            assertThrows(BackupMemoryLimitException::class.java) {
                NativeBackupReader.decode(input, ProtoBuf, stagedSize = size, heapBudgetBytes = 192L * 1024L * 1024L)
            }
            assertArrayEquals(header, input.readByteArray())
        }
        val legacySource = byteArrayOf(-94, 6, 2, 8, 1)
        val bytes = metadata + legacySource + byteArrayOf(0x78, 1) + List(100) { title(it, "a".repeat(600)) }.reduce { a, b -> a + b }
        val expected = wire(ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes))
        for (size in listOf(null, bytes.size.toLong())) {
            val budget = 160_000L
            check(bytes.size > budget / 3)
            val decoded = NativeBackupReader.decode(Buffer().write(bytes), ProtoBuf, stagedSize = size, heapBudgetBytes = budget)
            assertArrayEquals(expected, wire(decoded))
        }
    }

    @Test
    fun countsDenseChaptersAcrossRecordsAndIgnoresTagBytesInOpaqueStrings() {
        val chapter = BackupChapter("a", "b")
        val a = wire(Backup(listOf(BackupManga(1, "a", chapters = List(100) { chapter }))))
        val both = a + a
        // Noncanonical top-level varint forces the compatible whole-tail decoder.
        val legacy = byteArrayOf(0x8a.toByte(), 0) + both.copyOfRange(1, both.size)
        for (staged in listOf(true, false)) {
            fun read(bytes: ByteArray, budget: Long = 40_000) = NativeBackupReader.decode(
                Buffer().write(bytes),
                ProtoBuf,
                stagedSize = if (staged) bytes.size.toLong() else null,
                heapBudgetBytes = budget,
            )
            check(read(a).backupManga.single().chapters.size == 100)
            for (payload in listOf(both, legacy)) {
                assertThrows(BackupMemoryLimitException::class.java) { read(payload) }
            }
            assertThrows(BackupMemoryLimitException::class.java) { read(a, 16_000) }
            assertArrayEquals(both, wire(read(both, 100_000)))
            val text = title(1, "\u0082\u0001".repeat(200))
            assertArrayEquals(text, wire(read(text, 4_000)))
        }
    }

    @Test
    fun cancellationAlsoInterruptsLargeRowInspection() {
        val row = wire(Backup(listOf(BackupManga(1, "a", chapters = List(2048) { BackupChapter("a", "b") }))))
        assertThrows(CancellationException::class.java) {
            BackupObjectBudget(1_000_000).check(row) { throw CancellationException() }
        }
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
