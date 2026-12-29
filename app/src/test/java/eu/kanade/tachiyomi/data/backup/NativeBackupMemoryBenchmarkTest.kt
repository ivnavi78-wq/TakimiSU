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
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.protobuf.ProtoBuf
import okio.Buffer
import okio.buffer
import okio.gzip
import okio.sink
import okio.source
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import java.io.File
import java.security.MessageDigest
import java.util.HexFormat
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Opt-in synthetic JVM benchmark. Run each size and mode in a separate test process
 * with the same heap configuration. Compare SHA-256, sampled heap and elapsed time.
 * The original size comparison excludes gzip. The large fixture uses the native archive pipeline.
 * Both exclude database queries, SAF, portable snapshot generation and Android GC.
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

    // KMK -->
    private val languages = listOf("ru", "en", "ja", "ko")
    private val labels = listOf("Тестовая серия", "Test series", "テスト作品", "테스트 작품")
    private val largeTitles = 1_805
    private val largeChapters = 450_000

    @Test
    fun nativeArchiveWith450000Chapters() {
        val metadata = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(BackupCategory("Читаю", order = 7, id = 3)),
            backupSources = languages.mapIndexed { index, language -> BackupSource("Fixture $language", index + 1L) },
        )
        val warmup = encode(metadata.copy(backupManga = listOf(largeFixture(0))))
        ProtoBuf.decodeFromByteArray(Backup.serializer(), warmup)
        println("backup_large titles=$largeTitles chapters=$largeChapters batch_size=32 max_heap_bytes=${Runtime.getRuntime().maxMemory()}")
        val file = File.createTempFile("native-scale-", ".tachibk")
        try {
            val size = writeLargeArchive(file, metadata)
            val decoded = measure("decode", "backup_large") {
                file.source().gzip().buffer().use { NativeBackupReader.decode(it, ProtoBuf, maxBytes = size) }
            }
            measure("integrity", "backup_large") {
                assertEquals(largeTitles, decoded.backupManga.size)
                assertArrayEquals(encode(metadata), encode(decoded.copy(backupManga = emptyList())))
                ReadingSessionRestorePolicy.validateSnapshot(decoded.backupManga)
                BackupCategorySnapshotPolicy.validateLinks(decoded.backupCategories, decoded.backupManga)
                // Compare every serialized field, including reading history, without retaining another full graph.
                val serializer = BackupManga.serializer()
                for ((index, actual) in decoded.backupManga.withIndex()) {
                    assertArrayEquals(
                        ProtoBuf.encodeToByteArray(serializer, largeFixture(index)),
                        ProtoBuf.encodeToByteArray(serializer, actual),
                        "Unexpected restored fields at title $index",
                    )
                }
            }
            val rows = decoded.backupManga
            val total = rows.sumOf { it.chapters.size }
            assertEquals(largeChapters, total)
            val read = rows.sumOf { title -> title.chapters.count { it.read } }
            val bookmarks = rows.sumOf { title -> title.chapters.count { it.bookmark } }
            val positions = rows.sumOf { title -> title.chapters.count { it.lastPageRead > 0 } }
            assertEquals(largeTitles, positions)
            check(read in 1 until total && bookmarks in 1 until total)
            // KMK -->
            val removals = rows.sumOf { title -> title.chapters.count { !it.bookmark && it.bookmarkVersion == 2L } }
            check(removals in 1 until total)
            check(rows.all { title -> title.chapters.all { it.bookmark == (it.bookmarkVersion == 1L) } })
            println("backup_large bookmark_additions=$bookmarks bookmark_removals=$removals")
            // KMK <--
            val longestUrl = rows.maxOf { title -> title.chapters.maxOf { it.url.length } }
            check(longestUrl >= 200)
            println(
                "backup_large verified_titles=${rows.size} verified_chapters=$total read=$read bookmarks=$bookmarks positions=$positions " +
                    "min_chapters=${rows.minOf { it.chapters.size }} max_chapters=${rows.maxOf { it.chapters.size }} max_url_chars=$longestUrl",
            )
        } finally {
            file.delete()
        }
    }

    private fun writeLargeArchive(file: File, metadata: Backup): Long {
        val archive = PreparedBackupArchive()
        var size = 0L
        measure("prepare", "backup_large") {
            val sessions = ReadingSessionRestorePolicy.SnapshotValidator()
            val categories = BackupCategorySnapshotPolicy.LinkValidator(metadata.backupCategories)
            runBlocking {
                archive.encode({}) { emit ->
                    for (batch in (0 until largeTitles).asSequence().map(::largeFixture).chunked(32)) {
                        sessions.validate(batch) {}
                        categories.validate(batch)
                        val bytes = encode(Backup(backupManga = batch))
                        emit(bytes)
                        size += bytes.size
                    }
                    val tail = encode(metadata)
                    emit(tail)
                    size += tail.size
                }
            }
        }
        measure("write", "backup_large") {
            file.sink().buffer().use { archive.writeTo(it) {} }
        }
        println("backup_large payload_bytes=$size gzip_bytes=${file.length()} limit_bytes=${BoundedBackupPayload.MAX_BYTES}")
        measure("verify", "backup_large") {
            var favorites = 0
            var chapters = 0
            archive.verifyFragments(file.source(), {}) { bytes ->
                val entries = ProtoBuf.decodeFromByteArray(Backup.serializer(), bytes).backupManga
                favorites += entries.count { it.favorite }
                chapters += entries.sumOf { it.chapters.size }
            }
            assertEquals(largeTitles, favorites)
            assertEquals(largeChapters, chapters)
        }
        return size
    }

    private fun largeFixture(index: Int): BackupManga {
        // Partition the residual chapters by cumulative squared rank. Long arithmetic preserves both endpoints.
        fun cumulative(rank: Long) = (largeChapters - largeTitles).toLong() * rank * rank / (largeTitles.toLong() * largeTitles)
        val count = (1L + cumulative(index + 1L) - cumulative(index.toLong())).toInt()
        val active = count * 2 / 3 + 1
        val locale = index % languages.size
        val language = languages[locale]
        val series = "/$language/library/series/${index + 1}"
        // Exercise both short local paths and long source-specific links in the same backup.
        val root = if (index % 11 == 0) {
            "$series/archive/complete-collection-of-the-northern-coast-and-the-islands-beyond-the-sea/" +
                "special-illustrated-edition-with-extra-pages-and-alternative-cover-art"
        } else {
            series
        }
        val group = "Team-${index % 13}"
        val chapters = (1..count).map { n ->
            val upload = 1_600_000_000_000L + n * 86_400_000L
            BackupChapter(
                url = "$root/volume/${(n - 1) / 40 + 1}/chapter/$n?edition=$group&release=${index * 1000 + n}",
                name = when (language) {
                    "ru" -> "Глава $n"
                    "ja" -> "第${n}話"
                    "ko" -> "${n}화"
                    else -> "Chapter $n"
                },
                scanlator = group,
                read = n < active,
                bookmark = (index + n) % 17 == 0,
                // KMK -->
                bookmarkVersion = when ((index + n) % 17) {
                    0 -> 1L
                    1 -> 2L
                    else -> 0L
                },
                // KMK <--
                lastPageRead = if (n == active) index % 79 + 1L else 0L,
                chapterNumber = n.toFloat(),
                sourceOrder = (count - n).toLong(),
                dateUpload = upload,
                dateFetch = upload + 60_000,
            )
        }
        val opened = chapters[active - 1]
        val end = opened.dateFetch + 180_000L
        return BackupManga(
            source = locale + 1L,
            url = root,
            title = "${labels[locale]} · ${index + 1}",
            chapters = chapters,
            categories = listOf(7L),
            history = listOf(BackupHistory(opened.url, end, 90_000, listOf(BackupReadingSession("large-$index", end, 90_000)))),
        )
    }
    // KMK <--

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
        for (batch in (1..size).asSequence().map(::fixture).chunked(32)) {
            sessions.validate(batch) {}
            categories.validate(batch)
            BoundedBackupPayload.appendEncoded(buffer, encode(Backup(backupManga = batch)))
        }
        BoundedBackupPayload.appendEncoded(buffer, encode(metadata))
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

    private fun <T> measure(stage: String, prefix: String = "backup_benchmark", block: () -> T): T {
        System.gc()
        val runtime = Runtime.getRuntime()
        fun usedHeap(): Long = runtime.totalMemory() - runtime.freeMemory()
        val initial = usedHeap()
        val peak = AtomicLong(initial)
        val running = AtomicBoolean(true)
        fun sample() {
            peak.accumulateAndGet(usedHeap()) { previous, current -> maxOf(previous, current) }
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
            println("$prefix stage=$stage elapsed_ms=$elapsed heap_start_bytes=$initial heap_peak_sampled_bytes=${peak.get()}")
            return result
        } finally {
            running.set(false)
            sampler.join()
        }
    }
}
