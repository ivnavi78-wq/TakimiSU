package eu.kanade.tachiyomi.data.backup

import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupReadingSession
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Opt-in synthetic JVM benchmark. Run each size and mode in a separate test process
 * with the same heap configuration. Compare SHA-256, sampled heap and elapsed time.
 * It excludes database queries, SAF, gzip, portable snapshot generation and Android GC.
 */
@OptIn(ExperimentalSerializationApi::class)
@EnabledIfEnvironmentVariable(named = "TAKIMISU_BACKUP_BENCHMARK", matches = "1")
class NativeBackupMemoryBenchmarkTest {
    @Test
    fun `measure native protobuf export and decode`() {
        val size = System.getenv("TAKIMISU_BACKUP_BENCHMARK_SIZE")?.toInt() ?: 2000
        val mode = System.getenv("TAKIMISU_BACKUP_BENCHMARK_MODE") ?: "batch"
        require(size in setOf(100, 2000, 10000))
        require(mode in setOf("whole", "batch"))

        val metadata = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(BackupCategory("fixture", order = 7, id = 3)),
            backupSources = listOf(BackupSource("fixture", 1)),
            backupPreferences = listOf(BackupPreference("fixture", StringPreferenceValue("synthetic metadata"))),
        )
        // Warm the serializer before measuring the selected size.
        val warmup = encode(metadata.copy(backupManga = listOf(fixture(1))))
        ProtoBuf.decodeFromByteArray(Backup.serializer(), warmup)

        println("backup_benchmark mode=$mode titles=$size chapters_per_title=32 max_heap_bytes=${Runtime.getRuntime().maxMemory()}")
        val bytes = measure("encode") {
            when (mode) {
                "whole" -> encodeWhole(size, metadata)
                else -> encodeBatches(size, metadata)
            }
        }
        val digest = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        println("backup_benchmark payload_bytes=${bytes.size} sha256=$digest")

        val decoded = measure("decode") { ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes) }
        assertEquals(size, decoded.backupManga.size)
        assertArrayEquals(encode(metadata), encode(decoded.copy(backupManga = emptyList())))
        for ((index, manga) in decoded.backupManga.withIndex()) {
            assertEquals("/fixture/${index + 1}", manga.url)
            assertEquals(32, manga.chapters.size)
            assertEquals("session-${index + 1}", manga.history.single().readingSessions.single().id)
        }
    }

    private fun encodeWhole(size: Int, metadata: Backup): ByteArray {
        val entries = (1..size).map(::fixture)
        ReadingSessionRestorePolicy.validateSnapshot(entries)
        BackupCategorySnapshotPolicy.validateLinks(metadata.backupCategories, entries)
        return encode(metadata.copy(backupManga = entries)).also(BoundedBackupPayload::checkEncodedSize)
    }

    private fun encodeBatches(size: Int, metadata: Backup): ByteArray {
        val sessions = ReadingSessionRestorePolicy.SnapshotValidator()
        val categories = BackupCategorySnapshotPolicy.LinkValidator(metadata.backupCategories)
        val buffer = Buffer()
        var lastBatch = emptyList<BackupManga>()
        for (batch in (1..size).asSequence().map(::fixture).chunked(32)) {
            sessions.validate(batch) {}
            categories.validate(batch)
            if (lastBatch.isNotEmpty()) {
                BoundedBackupPayload.appendEncoded(buffer, encode(Backup(backupManga = lastBatch)))
            }
            lastBatch = batch
        }
        BoundedBackupPayload.appendEncoded(buffer, encode(metadata.copy(backupManga = lastBatch)))
        return buffer.readByteArray()
    }

    private fun fixture(id: Int): BackupManga = BackupManga(
        source = 1,
        url = "/fixture/$id",
        title = "Synthetic title $id",
        chapters = (1..32).map { chapter ->
            BackupChapter("/chapter/$chapter", "Synthetic chapter $chapter", bookmark = chapter == 1, lastPageRead = (chapter % 5).toLong())
        },
        categories = listOf(7L),
        history = listOf(BackupHistory("/chapter/1", 100, 20, listOf(BackupReadingSession("session-$id", 100, 20)))),
    )

    private fun encode(backup: Backup): ByteArray = ProtoBuf.encodeToByteArray(Backup.serializer(), backup)

    private fun <T> measure(stage: String, block: () -> T): T {
        System.gc()
        val memory = ManagementFactory.getMemoryMXBean()
        val initial = memory.heapMemoryUsage.used
        val peak = AtomicLong(initial)
        val running = AtomicBoolean(true)
        fun sample() {
            peak.accumulateAndGet(memory.heapMemoryUsage.used) { previous, current -> maxOf(previous, current) }
        }
        val sampler = thread(name = "backup-heap-sampler", isDaemon = true) {
            while (running.get()) {
                sample()
                Thread.sleep(2)
            }
        }
        val start = System.nanoTime()
        try {
            val result = block()
            sample()
            val elapsed = (System.nanoTime() - start) / 1_000_000
            println("backup_benchmark stage=$stage elapsed_ms=$elapsed heap_start_bytes=$initial heap_peak_sampled_bytes=${peak.get()}")
            return result
        } finally {
            running.set(false)
            sampler.join()
        }
    }
}
