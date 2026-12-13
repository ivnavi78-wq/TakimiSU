package tachiyomi.domain.chapter.service

import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter

class ChapterMigrationPlanTest {
    private fun chapter(id: Long, name: String, number: Double, read: Boolean = false, scanlator: String? = null) =
        Chapter.create().copy(id = id, name = name, chapterNumber = number, read = read, scanlator = scanlator, url = "/chapter/$id")

    @Test
    fun `radar continuation requires a real boundary and consecutive chapters`() {
        check(ChapterCoverage.contiguousAhead(setOf(1, 2), setOf(2, 3, 5)) == 1)
        check(ChapterCoverage.contiguousAhead(setOf(1, 2), setOf(3, 4, 5)) == 0)
        check(ChapterCoverage.contiguousAhead(setOf(1, 2), setOf(2, 4, 100)) == 0)
        check(ChapterCoverage.contiguousAhead(emptySet(), setOf(1, 2)) == 0)
    }

    @Test
    fun `radar whole numbers exclude extras parts and scoped editions`() {
        fun key(name: String, number: Double) = ChapterIdentity.identify(name, number)
        check(
            ChapterCoverage.unscopedWholeNumbers(
                listOf(
                    key("Chapter 2", 2.0),
                    key("Chapter 2", 2.0),
                    key("Chapter 3 part 1 of 2", 3.0),
                    key("Extra 4", 4.0),
                    key("Chapter 5.5", 5.5),
                ),
            ) == setOf(2),
        )
        check(
            ChapterCoverage.unscopedWholeNumbers(
                listOf(
                    key("Chapter 1", 1.0),
                    key("Season 2 Chapter 1", 1.0),
                ),
            ).isEmpty(),
        )
        check(ChapterCoverage.unscopedWholeNumbers(listOf(key("Volume 2 Chapter 1", 1.0))).isEmpty())
    }

    @Test
    fun `unmatched gaps and seasons are not marked read`() {
        val old = listOf(chapter(1, "Chapter 1", 1.0, true), chapter(3, "Chapter 3", 3.0, true))
        val target = listOf(chapter(11, "Chapter 1", 1.0), chapter(12, "Chapter 2", 2.0), chapter(13, "Season 2 Chapter 3", 3.0))
        check(ChapterMigrationPlan.resolve(old, target).map { it.read } == listOf(true, false, false))
    }

    @Test
    fun `existing target read and bookmarks survive even without matches`() {
        val target = chapter(11, "Chapter 1", 1.0, true).copy(bookmark = true, lastPageRead = 7)
        val match = ChapterMigrationPlan.resolve(emptyList(), listOf(target)).single()
        check(match.read && match.bookmark && match.target.lastPageRead == 7L)
    }

    @Test
    fun `complete split read cannot be assembled across translations`() {
        val target = chapter(11, "Chapter 15", 15.0)
        val old = listOf(
            chapter(1, "Chapter 15 part 1 of 2", 15.0, true, "A"),
            chapter(2, "Chapter 15 part 2 of 2", 15.0, false, "A"),
            chapter(3, "Chapter 15 part 1 of 2", 15.0, false, "B"),
            chapter(4, "Chapter 15 part 2 of 2", 15.0, true, "B"),
        )
        check(!ChapterMigrationPlan.resolve(old, listOf(target)).single().read)
        check(ChapterMigrationPlan.resolve(old.map { if (it.id == 2L) it.copy(read = true) else it }, listOf(target)).single().read)
        check(!ChapterMigrationPlan.resolve(listOf(old[0], old[3]), listOf(target)).single().read)
    }

    @Test
    fun `read whole covers only complete target translations`() {
        val old = chapter(1, "Chapter 15", 15.0, true)
        val target = listOf(
            chapter(11, "Chapter 15 part 1 of 2", 15.0, scanlator = "A"),
            chapter(12, "Chapter 15 part 2 of 2", 15.0, scanlator = "A"),
            chapter(13, "Chapter 15 part 1 of 2", 15.0, scanlator = "B"),
        )
        check(ChapterMigrationPlan.resolve(listOf(old), target).map { it.read } == listOf(true, true, false))
    }

    @Test
    fun `physical page position requires same source url and translation`() {
        val old = chapter(1, "Chapter 1", 1.0, scanlator = "A").copy(lastPageRead = 7)
        val target = old.copy(id = 11, lastPageRead = 0)
        val match = ChapterMigrationPlan.resolve(listOf(old), listOf(target)).single()
        check(ChapterMigrationPlan.pagePositionSource(match, true)?.lastPageRead == 7L)
        check(ChapterMigrationPlan.pagePositionSource(match, false) == null)
        val other = ChapterMigrationPlan.resolve(listOf(old), listOf(target.copy(scanlator = "B"))).single()
        check(ChapterMigrationPlan.pagePositionSource(other, true) == null)
        val changed = ChapterMigrationPlan.resolve(listOf(old), listOf(target.copy(url = "/different"))).single()
        check(ChapterMigrationPlan.pagePositionSource(changed, true) == null)
    }

    @Test
    fun `replacement rejects unmatched meaningful state but not unread gaps`() {
        val old = listOf(
            chapter(1, "Chapter 1", 1.0, true),
            chapter(2, "Chapter 2", 2.0).copy(bookmark = true),
            chapter(3, "Chapter 3", 3.0),
        )
        check(ChapterMigrationPlan.uncoveredProgress(old, emptyList(), false) == setOf(1L, 2L))
        check(ChapterMigrationPlan.uncoveredProgress(old, listOf(chapter(11, "Chapter 1", 1.0)), false) == setOf(2L))
    }

    @Test
    fun `replacement requires complete split coverage and physical alignment for unread offsets`() {
        val whole = chapter(1, "Chapter 15", 15.0, true)
        val parts = listOf(
            chapter(11, "Chapter 15 part 1 of 2", 15.0),
            chapter(12, "Chapter 15 part 2 of 2", 15.0),
        )
        check(ChapterMigrationPlan.uncoveredProgress(listOf(whole), parts.take(1), false) == setOf(1L))
        check(ChapterMigrationPlan.uncoveredProgress(listOf(whole), parts, false).isEmpty())
        val partial = chapter(2, "Chapter 2", 2.0).copy(lastPageRead = 5)
        val target = partial.copy(id = 22, lastPageRead = 0)
        check(ChapterMigrationPlan.uncoveredProgress(listOf(partial), listOf(target), false) == setOf(2L))
        check(ChapterMigrationPlan.uncoveredProgress(listOf(partial), listOf(target), true).isEmpty())
    }

    @Test
    fun `projected progress is not evidence of a successful write`() {
        val old = chapter(1, "Chapter 1", 1.0, true).copy(bookmark = true)
        val target = chapter(11, "Chapter 1", 1.0)
        check(ChapterMigrationPlan.uncoveredProgress(listOf(old), listOf(target), false).isEmpty())
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target), false) == setOf(1L))
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target.copy(read = true)), false) == setOf(1L))
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target.copy(read = true, bookmark = true)), false).isEmpty())
    }

    @Test
    fun `persisted partial page must match physical identity and actual offset`() {
        val old = chapter(1, "Chapter 1", 1.0, scanlator = "A").copy(lastPageRead = 7)
        val target = old.copy(id = 11, lastPageRead = 3)
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target), true) == setOf(1L))
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target.copy(lastPageRead = 7)), true).isEmpty())
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), listOf(target.copy(lastPageRead = 7)), false) == setOf(1L))
    }

    @Test
    fun `persisted split coverage requires all parts to be read`() {
        val old = chapter(1, "Chapter 15", 15.0, true)
        val parts = listOf(
            chapter(11, "Chapter 15 part 1 of 2", 15.0, true, "A"),
            chapter(12, "Chapter 15 part 2 of 2", 15.0, false, "A"),
        )
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), parts, false) == setOf(1L))
        check(ChapterMigrationPlan.uncoveredPersistedProgress(listOf(old), parts.map { it.copy(read = true) }, false).isEmpty())
    }

    @Test
    fun `progress update never clears read bookmark or lowers page offset`() {
        val old = chapter(1, "Chapter 1", 1.0, true).copy(bookmark = true, lastPageRead = 9)
        check(ChapterMigrationPlan.progressUpdate(old, old.copy(read = false, bookmark = false, lastPageRead = 2)) == null)
    }

    @Test
    fun `progress update contains only advancing fields and no stale chapter metadata`() {
        val old = chapter(1, "Chapter 1", 1.0).copy(lastPageRead = 2)
        val expected = old.copy(read = true, bookmark = true, lastPageRead = 5, url = "/stale", name = "stale", version = 99)
        val update = checkNotNull(ChapterMigrationPlan.progressUpdate(old, expected))
        check(update == tachiyomi.domain.chapter.model.ChapterUpdate(id = 1, read = true, bookmark = true, lastPageRead = 5))
    }

    @Test
    fun `date transfer is explicit and unchanged updates are omitted`() {
        val old = chapter(1, "Chapter 1", 1.0).copy(dateFetch = 10)
        val expected = old.copy(dateFetch = 7)
        check(ChapterMigrationPlan.progressUpdate(old, expected) == null)
        check(
            ChapterMigrationPlan.progressUpdate(old, expected, copyDateFetch = true) ==
                tachiyomi.domain.chapter.model.ChapterUpdate(id = 1, dateFetch = 7),
        )
        check(ChapterMigrationPlan.progressUpdate(old, old, copyDateFetch = true) == null)
    }

    @Test
    fun `different target identities cannot be used for progress update`() {
        val old = chapter(1, "Chapter 1", 1.0)
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException::class.java) {
            ChapterMigrationPlan.progressUpdate(old, old.copy(id = 2, read = true))
        }
    }

    // KMK -->
    @Test
    fun defaultVolumeNeedsContinuousEvidenceInBothDirections() {
        val old = (0..264).map { chapter(it.toLong(), "Том 1 Глава $it", it.toDouble(), it in 1..212) }
        val target = (0..286).map { chapter(it + 500L, "Глава $it", it.toDouble()) }
        fun missing(a: List<Chapter>, b: List<Chapter>) =
            ChapterMigrationPlan.uncoveredProgress(a, b, sameSource = false, alignDefaultVolume = true)
        check(ChapterMigrationPlan.uncoveredProgress(old, target, false).size == 212)
        check(missing(old, target).isEmpty())
        val matches = ChapterMigrationPlan.resolve(old, target, alignDefaultVolume = true)
        check(matches.filter { it.read }.map { it.target.id } == (501L..712L).toList())
        val saved = matches.map { it.target.copy(read = it.read) }
        check(ChapterMigrationPlan.uncoveredPersistedProgress(old, target, false, true).size == 212)
        check(ChapterMigrationPlan.uncoveredPersistedProgress(old, saved, false, true).isEmpty())
        check(missing(saved, old.map { it.copy(read = false) }).isEmpty())
        check(missing(old, target.take(201)).size == 12)
        check(missing(old, target.filterNot { it.chapterNumber == 7.0 }).isNotEmpty())
        check(missing(old, target + target.last().copy(id = 999L)).isNotEmpty())
        check(missing(old, target.map { it.copy(name = "Сезон 2 ${it.name}") }).isNotEmpty())
        check(missing(old, target.map { it.copy(name = "Том 2 ${it.name}") }).isNotEmpty())
        check(missing(old + chapter(999, "Том 2 Глава 1", 1.0), target).isNotEmpty())
        check(missing(old.map { if (it.id == 3L) it.copy(read = false, lastPageRead = 8) else it }, target) == setOf(3L))
    }
    // KMK <--

    // KMK -->
    // KMK -->
    @Test
    fun reportOneAnonymousCategoryPerBlockedChapter() {
        val source = (1..8).map { chapter(it.toLong(), "Глава $it", it.toDouble(), true) }.toMutableList()
        source[0] = source[0].copy(read = false, lastPageRead = 5)
        source[5] = source[5].copy(name = "Бонус 6")
        source[6] = source[6].copy(name = "Глава 9")
        val target = listOf(
            chapter(11, "Глава 1", 1.0),
            chapter(13, "Сезон 2 Глава 3", 3.0),
            chapter(14, "Том 2 Глава 4", 4.0),
            chapter(15, "Глава 5 Часть 1 из 2", 5.0),
            chapter(16, "Глава 6", 6.0),
            chapter(17, "Глава 7", 7.0),
            chapter(18, "Глава 8", 8.0),
        )
        val missing = ChapterMigrationPlan.uncoveredProgress(source, target, sameSource = false, alignDefaultVolume = true)
        check(missing == (1L..7L).toSet())
        val reasons = ChapterMigrationPlan.conflictCounts(source, target, missing)
        check(reasons.values.sum() == missing.size)
        check(reasons.keys == setOf("unfinished_page", "missing_number", "season_mismatch", "volume_mismatch", "split_chapter", "extra_chapter", "unknown_identity"))
        check(ChapterMigrationPlan.conflictCounts(source, target, emptySet()).isEmpty())
    }
    // KMK <--
    // KMK <--

    // KMK -->
    @Test
    fun numberedMoveTransfersOnlyMarkedNumbersAndWarnsAboutTheRest() {
        val source = (1..212).map {
            chapter(it.toLong(), "Том 1 Глава $it", it.toDouble(), it != 4)
                .copy(mangaId = 80, bookmark = it == 1 || it == 37, lastPageRead = if (it == 4) 7 else 0)
        }
        val target = (1..287).filterNot { it == 37 || it == 101 }.map {
            chapter(500L + it, "Глава $it", it.toDouble(), it == 286).copy(mangaId = 90)
        }
        val strict = ChapterMovePlan.prepare(source, target, sameSource = false, byNumber = false)
        val plan = ChapterMovePlan.prepare(source, target, sameSource = false, byNumber = true)
        check(strict.review.keptRead == 0 && !plan.authorizedBy(strict.review))
        with(plan.review) {
            check(canMove && keptRead == 209 && read == 211 && keptBookmarks == 1 && bookmarks == 2)
            check(missed == 3 && missingNumbers == listOf("4", "37", "101") && lostPositions == 1)
            check(next == "213" && hasNext && numberMatches == 209)
        }
        val saved = plan.matches.map { it.target.copy(read = it.read, bookmark = it.bookmark) }
        check(saved.first().bookmark && saved.single { it.id == 786L }.read)
        check(saved.none { it.chapterNumber == 4.0 && (it.read || it.lastPageRead != 0L) })
        check(plan.matches.all { ChapterMigrationPlan.pagePositionSource(it, sameSource = true) == null })
        check(plan.saved(source, saved))
        check(!plan.saved(source, target))
        check(!plan.saved(source, saved.map { it.copy(bookmark = false) }))
        check(!plan.saved(source, saved.map { it.copy(url = "/new") }))
        check(!plan.saved(source.drop(1), saved))
    }

    @Test
    fun confirmationBindsTheActualChaptersEvenWhenTotalsAreUnchanged() {
        val source = listOf(chapter(1, "Глава 7", 7.0, true))
        val target = listOf(chapter(2, "Глава 7", 7.0), chapter(3, "Глава 8", 8.0))
        fun plan(items: List<Chapter>) = ChapterMovePlan.prepare(source, items, false, true)
        val approved = plan(target).review
        check(plan(target.reversed()).authorizedBy(approved))
        check(!plan(target.map { it.copy(mangaId = 42) }).authorizedBy(approved))
        check(!plan(target.map { it.copy(url = "/elsewhere") }).authorizedBy(approved))
        check(!plan(target.map { it.copy(scanlator = "Another") }).authorizedBy(approved))
        check(!plan(target.map { it.copy(bookmark = true) }).authorizedBy(approved))
        check(!ChapterMovePlan.prepare(source.map { it.copy(read = false) }, target, false, true).authorizedBy(approved))
    }

    @Test
    fun numberFallbackCannotJoinSeasonsRepeatedNumbersOrSpecials() {
        fun plan(from: String, to: String, repeat: Boolean = false, number: Double = 5.0): ChapterMovePlan {
            val destination = chapter(2, to, number)
            return ChapterMovePlan.prepare(
                listOf(chapter(1, from, number, true)),
                if (repeat) listOf(destination, destination.copy(id = 3, scanlator = "B")) else listOf(destination),
                false,
                true,
            )
        }
        for (blocked in listOf(
            plan("Сезон 1 Глава 5", "Сезон 2 Глава 5"),
            plan("Том 1 Глава 5", "Том 2 Глава 5"),
            plan("Том 1 Глава 5", "Глава 5", repeat = true),
            plan("Том 1 Глава 5", "Бонус 5"),
            plan("Том 1 Глава 5", "Глава 5 Часть 1 из 2"),
            plan("Том 1 Глава 5", "Глава 6"),
        )) {
            check(!blocked.review.canMove && !blocked.authorizedBy(blocked.review))
            check(blocked.matches.none { it.read })
        }
        check(plan("Том 2 Глава 5.5", "Глава 5,5", number = 5.5).matches.single().read)
    }

    @Test
    fun unfinishedPageIsNeverGuessedAcrossSources() {
        val original = chapter(1, "Chapter 3", 3.0, false).copy(lastPageRead = 9, bookmark = true)
        val target = original.copy(id = 2, bookmark = false, lastPageRead = 0)
        val move = ChapterMovePlan.prepare(listOf(original), listOf(target), false, true)
        check(move.review.canMove && move.review.lostPositions == 1 && move.review.keptBookmarks == 1)
        check(move.matches.single().bookmark && !move.matches.single().read)
        check(move.saved(listOf(original), listOf(target.copy(bookmark = true))))
        check(!ChapterMovePlan.prepare(listOf(original), listOf(target), true, true).authorizedBy(move.review))
    }
    // KMK <--
}
