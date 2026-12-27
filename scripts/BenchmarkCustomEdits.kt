// KMK --> Isolated Linux driver. Launch only through benchmark_custom_edits.py.
import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.runBlocking
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.manga.model.CustomMangaInfo
import java.io.File
import kotlin.math.ceil
import kotlin.system.measureNanoTime

private const val OWNERS = 1813L

private fun benchmark(name: String, count: Int, operation: (Long) -> Unit) {
    val bytes = AtomicFile.publishedBytes
    val times = LongArray(count)
    for (i in times.indices) times[i] = measureNanoTime { operation(i + 1L) }
    times.sort()
    fun percentile(p: Double) = times[ceil(p * count).toInt() - 1] / 1000
    println(
        name + " count=" + count + " total_ms=" + times.sum() / 1_000_000 +
            " p50_us=" + percentile(0.50) + " p95_us=" + percentile(0.95) + " p99_us=" + percentile(0.99) +
            " max_us=" + times.last() / 1000 + " published_bytes=" + (AtomicFile.publishedBytes - bytes),
    )
}

private fun measureWrites(folder: File) {
    val context = Context(folder)
    val repo = CustomMangaRepositoryImpl(context)
    check(repo.highestReservedId() == 0L)
    // Warm up the Kotlin serializers and filesystem calls before creating the measured file.
    val warm = File(folder, "warm").apply { check(mkdir()) }
    val bootstrap = CustomMangaRepositoryImpl(Context(warm))
    for (id in 1L..100L) bootstrap.set(CustomMangaInfo(id, "Warm " + id))
    benchmark("add", OWNERS.toInt()) { id ->
        repo.set(CustomMangaInfo(id, "Правка " + id, description = "Карточка " + id))
    }
    val published = File(folder, "edits.json")
    println("full_bytes=" + published.length())
    benchmark("rewrite", 240) { id -> repo.set(CustomMangaInfo(id, "Новое " + id)) }
    benchmark("journal", 180) { id ->
        val previous = checkNotNull(repo.getRevisionStrict(id))
        val next = previous.copy(title = "Из архива " + id, modifiedAtMillis = previous.modifiedAtMillis + 1)
        check(repo.beginRestore(previous, next, "before" + id, "after" + id))
        check(repo.get(id) == previous)
        repo.finishRestore("after" + id, committed = true)
        check(repo.get(id) == next)
    }
    benchmark("clear", 120) { id -> repo.set(CustomMangaInfo(id, null)) }
    val reopened = CustomMangaRepositoryImpl(context)
    check(reopened.highestReservedId() == OWNERS)
    for (id in 1L..OWNERS) {
        val expected = when {
            id <= 120L -> null
            id <= 180L -> "Из архива " + id
            id <= 240L -> "Новое " + id
            else -> "Правка " + id
        }
        check(reopened.getStrict(id)?.title == expected)
        check(checkNotNull(reopened.getRevisionStrict(id)).modifiedAtMillis > 0)
        check(reopened.getRevisionStrict(id) == repo.getRevisionStrict(id))
    }
    println("reopened=$OWNERS cleared=120 final_bytes=" + published.length())
}

private fun legacyCases(folder: File, sequence: Long) {
    fun legacy(name: String, text: String): CustomMangaRepositoryImpl {
        val target = File(folder, name).apply { check(mkdir()) }
        File(target, "edits.json").writeText(text)
        return CustomMangaRepositoryImpl(Context(target))
    }
    val conflict = """{"mangas":[{"id":7,"title":"A"},{"id":7,"title":"B"}]}"""
    val duplicate = legacy("duplicate", conflict)
    check(duplicate.highestReservedId() == null)
    check(runCatching { duplicate.set(CustomMangaInfo(7, "changed")) }.isFailure)
    check(File(folder, "duplicate/edits.json").readText() == conflict)
    val max = legacy("limit", """{"mangas":[{"id":9223372036854775807,"title":"old"}]}""")
    val bound = max.highestReservedId()
    val overflow = bound != null && runCatching { Math.addExact(bound, 1L) }.exceptionOrNull() is ArithmeticException
    check(duplicate.nextMangaId(3) { error("Unreadable data must refuse allocation") } == null)
    check(max.nextMangaId(100) { sequence } == 201L)
    check(max.nextMangaId(500) { sequence } == 501L)
    check(max.nextMangaId(Long.MAX_VALUE - 1L) { 0L } == null)
    check(max.nextMangaId(0L) { Long.MAX_VALUE } == null)
    val ordinary = legacy("ordinary", """{"mangas":[{"id":77,"title":"old"}]}""")
    check(ordinary.nextMangaId(5L) { error("Unexpected sequence lookup") } == 78L)
    max.set(CustomMangaInfo(300, "orphan"))
    max.set(CustomMangaInfo(300, null))
    max.set(CustomMangaInfo(Long.MAX_VALUE - 3, "reserved"))
    max.set(CustomMangaInfo(Long.MAX_VALUE - 3, null))
    val reopened = CustomMangaRepositoryImpl(Context(File(folder, "limit")))
    check(reopened.nextMangaId(4) { 0L } == 301L)
    check(reopened.nextMangaId(Long.MAX_VALUE - 4) { 0L } == Long.MAX_VALUE - 2)
    check(reopened.nextMangaId(Long.MAX_VALUE - 2) { 0L } == Long.MAX_VALUE - 1)
    check(reopened.getStrict(Long.MAX_VALUE)?.title == "old")
    println("duplicate_refused=true old_allocator_overflow=" + overflow + " safe_allocation=true")
}

fun main(args: Array<String>) {
    val folder = File(args[0])
    check(folder.parentFile.name.startsWith("takimisu-db11-") && folder.isDirectory)
    val context = Context(folder)
    when (args[1]) {
        "bench" -> {
            measureWrites(folder)
            legacyCases(folder, args[2].toLong())
        }
        "prepare" -> {
            val repo = CustomMangaRepositoryImpl(context, readOwner = { args[4] }) { args[2] }
            runBlocking { repo.awaitReady() }
            val old = checkNotNull(repo.getStrict(1))
            check(old.title == "old")
            val next = CustomMangaInfo(1, "new", modifiedAtMillis = 5000L)
            check(repo.beginRestore(old, next, args[2], args[3]))
            check(repo.get(1) == old)
            Runtime.getRuntime().halt(71)
        }
        "open" -> {
            var calls = 0
            val repo = CustomMangaRepositoryImpl(context, readOwner = { args[3] }) {
                calls++
                args[2]
            }
            runBlocking { repo.awaitReady() }
            val bound = repo.highestReservedId()
            if (bound == null) {
                check(repo.get(1) == null && runCatching { repo.getStrict(1) }.isFailure)
                check(runCatching { repo.set(CustomMangaInfo(1, "wrong library")) }.isFailure)
                check(repo.nextMangaId(1) { 1 } == null)
            }
            val edit = if (bound == null) "blocked" else repo.getStrict(1)?.title
            println("receipt_calls=$calls reserved=$bound title=$edit")
        }
        else -> error("Unknown probe")
    }
}
// KMK <--
