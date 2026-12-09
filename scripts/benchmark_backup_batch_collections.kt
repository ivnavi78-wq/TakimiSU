// Standalone collection-only benchmark; no Android, database, protobuf or private data.
// kotlinc scripts/benchmark_backup_batch_collections.kt -include-runtime -d /tmp/takimi-batches.jar
// java -Xmx256m -jar /tmp/takimi-batches.jar
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import kotlin.random.Random

private data class Manga(val id: Long, val occurrence: Int)

private fun eager(entries: List<Manga>) = entries.distinctBy { it.id }.chunked(32)

private fun lazyBatches(entries: List<Manga>) = entries.asSequence().distinctBy { it.id }.chunked(32)

private fun checksum(batches: Iterable<List<Manga>>): Long {
    var checksum = 0L
    for (batch in batches) for (entry in batch) checksum = checksum * 31 + entry.occurrence
    return checksum
}

fun main() {
    val random = Random(42)
    repeat(100) { run ->
        val list = List(run * 13) { Manga(random.nextLong(0, 300), it) }
        check(eager(list) == lazyBatches(list).toList())
    }
    println("Batch order and first-occurrence equivalence: 100/100")
    val bean = ManagementFactory.getThreadMXBean() as ThreadMXBean
    check(bean.isThreadAllocatedMemorySupported)
    bean.isThreadAllocatedMemoryEnabled = true
    val thread = Thread.currentThread().id
    for (n in listOf(100, 2000, 10000)) {
        val list = List(n) { Manga((it - it / 10).toLong(), it) }
        val baseline = { checksum(eager(list)) }
        val candidate = { checksum(lazyBatches(list).asIterable()) }
        repeat(1000) { check(baseline() == candidate()) }
        val result = mutableListOf<Long>()
        val result2 = mutableListOf<Long>()
        fun measure(block: () -> Long): Long {
            val before = bean.getThreadAllocatedBytes(thread)
            var sum = 0L
            repeat(50) { sum = sum xor block() }
            check(sum == 0L)
            return (bean.getThreadAllocatedBytes(thread) - before) / 50
        }
        repeat(7) {
            result.add(measure(baseline))
            result2.add(measure(candidate))
        }
        println("input=$n eager_alloc_B=${result.sorted()[3]} lazy_alloc_B=${result2.sorted()[3]}")
    }
}
