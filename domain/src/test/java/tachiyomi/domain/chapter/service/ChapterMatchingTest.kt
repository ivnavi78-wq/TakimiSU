package tachiyomi.domain.chapter.service

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ChapterMatchingTest {
    private fun key(name: String, number: Double) = ChapterIdentity.identify(name, number)
    private fun item(id: Long, name: String, number: Double, read: Boolean = false) =
        ChapterCoverage.Item(id, key(name, number), read)

    @Test
    fun identity() {
        check(key("第３巻 第１５話", 15.0).volume == 3)
        check(key("시즌 2 15화", 15.0).season == 2)
        check(key("第15话", 15.0).number?.toInt() == 15)
        check(key("Глава 15", 75.0).kind == ChapterIdentity.Kind.UNKNOWN)
        check(key("第15話 番外編", 15.0).kind == ChapterIdentity.Kind.EXTRA)
        check(key("Глава 15.5", 15.5).kind == ChapterIdentity.Kind.FRACTION)
        check(key("Глава 15 часть 4 из 3", 15.0).kind == ChapterIdentity.Kind.UNKNOWN)
        check(ChapterIdentity.compare(key("Season 1 Chapter 15", 15.0), key("Сезон 2 Глава 15", 15.0)) == ChapterIdentity.Match.DIFFERENT)
        check(ChapterIdentity.compare(key("Chapter 15", 15.0), key("Сезон 2 Глава 15", 15.0)) == ChapterIdentity.Match.POSSIBLE)
    }

    @Test
    fun coverage() {
        val whole = item(100, "Chapter 15", 15.0)
        val parts = (1..3).map { item(it.toLong(), "Chapter 15 part $it of 3", 15.0, it != 3) }
        check(ChapterCoverage.resolve(whole, parts, listOf(whole))?.allRead == false)
        check(ChapterCoverage.resolve(whole, parts.map { it.copy(read = true) }, listOf(whole))?.allRead == true)
        check(ChapterCoverage.resolve(whole, parts.take(2), listOf(whole)) == null)
        check(ChapterCoverage.resolve(whole, parts.take(2) + parts.first().copy(id = 9), listOf(whole)) == null)
        check(ChapterCoverage.resolve(parts.first(), listOf(whole.copy(read = true)), parts)?.allRead == true)
        check(ChapterCoverage.resolve(parts.first(), listOf(whole.copy(read = true)), parts.take(2)) == null)
        check(ChapterCoverage.resolve(whole, listOf(item(1, "Chapter 15.1", 15.1, true)), listOf(whole)) == null)
        check(ChapterCoverage.resolve(whole, listOf(item(1, "Season 2 Chapter 15", 15.0, true)), listOf(whole)) == null)
    }

    @Test
    fun splitHints() {
        val whole = (14..16).map { item(it.toLong(), "Chapter $it", it.toDouble()) }
        val split = (14..16).flatMap { n ->
            (1..3).map { p -> item((n * 10 + p).toLong(), "Chapter $n.$p", n + p / 10.0) }
        }
        check(ChapterSplitHints.infer(whole[1], split, whole)?.candidateIds == setOf(151L, 152L, 153L))
        check(ChapterSplitHints.infer(whole[1], split.filterNot { it.id == 152L }, whole) == null)
        check(ChapterSplitHints.infer(whole.last(), split, whole) == null)
        check(ChapterSplitHints.infer(whole[1], split + item(999, "Chapter 15.5 Extra", 15.5), whole) == null)
    }

    @Test
    fun numberingHints() {
        val titles = listOf("The first encounter", "The lost kingdom", null, "The final journey", "Return of the hero")
        val local = titles.mapIndexed { i, title ->
            ChapterNumberingHints.Item(i.toLong(), key("Season 2 Chapter ${i + 13}", (i + 13).toDouble()), title)
        }
        val remote = titles.mapIndexed { i, title ->
            ChapterNumberingHints.Item((i + 100).toLong(), key("Chapter ${i + 73}", (i + 73).toDouble()), title)
        }
        check(ChapterNumberingHints.infer(local[2], local, remote)?.targetIds == setOf(102L))
        check(ChapterNumberingHints.infer(local[2], local, remote + remote[2].copy(id = 999)) == null)
        check(ChapterNumberingHints.infer(local[2], local, remote.map { if (it.id == 104L) it.copy(key = key("Chapter 80", 80.0)) else it }) == null)
        check(ChapterNumberingHints.infer(local[2], local, remote.take(3)) == null)
    }

    @Test
    fun variants() {
        val a = Chapter.create().copy(id = 1, mangaId = 1, name = "Chapter 15", chapterNumber = 15.0, url = "/a", scanlator = "A", read = true)
        val b = a.copy(id = 2, url = "/b", scanlator = "B", read = false, bookmark = true)
        val group = ChapterVariants.group(listOf(a, b)).single()
        check(group.versions.size == 2 && group.isRead && group.hasBookmark)
        check(!ChapterVariants.canReusePagePosition(a, b))
        check(ChapterVariants.canReusePagePosition(a, a))
        check(ChapterVariants.group(listOf(a, b.copy(name = "Season 2 Chapter 15"))).size == 2)
        check(ChapterVariants.group(listOf(a, b.copy(name = "Chapter 15 Extra"))).size == 2)
    }

    // KMK -->
    @Test
    fun mixedScriptCoverage() {
        val target = item(50, "第2季 第12話", 12.0)
        val parts = listOf(
            item(1, "시즌2 12화 파트1/2", 12.1, true),
            item(2, "第２季 第１２話 パート２/２", 12.2, true),
        )
        check(ChapterCoverage.resolve(target, parts, listOf(target))?.allRead == true)
        check(ChapterCoverage.resolve(target, parts.map { it.copy(id = 1) }, listOf(target)) == null)
        check(ChapterCoverage.resolve(target, parts, listOf(item(50, "Season 2 Chapter 12 Part 1/2", 12.0))) == null)
        check(ChapterCoverage.resolve(target, parts + item(3, "12화", 12.0), listOf(target)) == null)
        check(key("12화 파트1/0", 12.0).kind == ChapterIdentity.Kind.UNKNOWN)
        check(key("第12話 番外編", 12.0).kind == ChapterIdentity.Kind.EXTRA)
        check(ChapterCoverage.contiguousAhead(setOf(Int.MAX_VALUE), setOf(Int.MAX_VALUE, Int.MIN_VALUE)) == 0)
    }
    // KMK <--
}
