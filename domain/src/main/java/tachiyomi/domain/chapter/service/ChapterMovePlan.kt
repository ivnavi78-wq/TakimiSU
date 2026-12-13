package tachiyomi.domain.chapter.service

import tachiyomi.domain.chapter.model.Chapter
import java.math.BigDecimal
import java.security.MessageDigest

// KMK -->
/** A one-time review is held in memory only. No names, URL or chapter data go to diagnostics. */
data class ChapterMoveReview internal constructor(
    val byNumber: Boolean,
    val read: Int,
    val keptRead: Int,
    val bookmarks: Int,
    val keptBookmarks: Int,
    val lostPositions: Int,
    val missed: Int,
    val missingNumbers: List<String>,
    val numberMatches: Int,
    val next: String?,
    val hasNext: Boolean,
    private val stamp: List<Byte>,
) {
    val canMove: Boolean get() = read == 0 || keptRead > 0
}

/** Calculate the review from the same matches that will be written, including the target's existing progress. */
class ChapterMovePlan private constructor(
    val review: ChapterMoveReview,
    val matches: List<ChapterMigrationPlan.Match>,
    private val original: List<Chapter>,
    private val expected: List<Chapter>,
) {
    fun authorizedBy(approval: ChapterMoveReview): Boolean = approval.byNumber && approval.canMove && approval == review

    /** A previous acknowledgement covers only the gaps shown then. Verify every promised row again before removal. */
    fun saved(source: List<Chapter>, destination: List<Chapter>): Boolean {
        if (source != original || destination.size != expected.size) return false
        val persisted = destination.associateBy { it.id }
        return expected.all { wanted ->
            val row = persisted[wanted.id] ?: return@all false
            row.mangaId == wanted.mangaId && row.url == wanted.url && row.name == wanted.name &&
                row.chapterNumber == wanted.chapterNumber && row.scanlator == wanted.scanlator &&
                (!wanted.read || row.read) && (!wanted.bookmark || row.bookmark) && row.lastPageRead >= wanted.lastPageRead
        }
    }

    companion object {
        fun prepare(
            source: List<Chapter>,
            destination: List<Chapter>,
            sameSource: Boolean,
            byNumber: Boolean,
        ): ChapterMovePlan {
            require(destination.isNotEmpty())
            val matches = ChapterMigrationPlan.resolve(source, destination, alignDefaultVolume = true, byNumber = byNumber)
            val expected = matches.map { match ->
                val page = ChapterMigrationPlan.pagePositionSource(match, sameSource)?.lastPageRead ?: 0L
                match.target.copy(read = match.read, bookmark = match.bookmark, lastPageRead = maxOf(match.target.lastPageRead, page))
            }
            val reverse = ChapterMigrationPlan.resolve(expected, source, alignDefaultVolume = true, byNumber = byNumber)
            var lostRead = 0
            var lostBookmarks = 0
            var lostPositions = 0
            var missed = 0
            val numbers = sortedSetOf<BigDecimal>()
            var highest: BigDecimal? = null
            for (match in reverse) {
                val row = match.target
                val missingRead = row.read && !match.sourceRead
                val missingBookmark = row.bookmark && match.sourceChapters.none { it.bookmark }
                val missingPosition = !row.read && row.lastPageRead > 0 &&
                    (ChapterMigrationPlan.pagePositionSource(match, sameSource)?.lastPageRead ?: 0L) < row.lastPageRead
                if (missingRead) lostRead++
                if (missingBookmark) lostBookmarks++
                if (missingPosition) lostPositions++
                val lost = missingRead || missingBookmark || missingPosition
                if (lost) missed++
                if (row.read || lost) {
                    val key = ChapterIdentity.identify(row.name, row.chapterNumber)
                    val number = key.number
                    if (lost && key.kind != ChapterIdentity.Kind.UNKNOWN && number != null) numbers.add(number)
                    if (row.read && key.kind == ChapterIdentity.Kind.WHOLE && number != null && key.season == null) {
                        highest = highest?.max(number) ?: number
                    }
                }
            }
            val next = highest?.plus(BigDecimal.ONE)
            val read = source.count { it.read }
            val bookmarks = source.count { it.bookmark }
            val review = ChapterMoveReview(
                byNumber, read, read - lostRead, bookmarks, bookmarks - lostBookmarks, lostPositions, missed,
                numbers.take(6).map { it.toPlainString() },
                matches.count { it.evidence == null && it.sourceChapters.any { chapter -> chapter.read || chapter.bookmark } },
                next?.toPlainString(),
                next != null && destination.any {
                    val key = ChapterIdentity.identify(it.name, it.chapterNumber)
                    key.kind == ChapterIdentity.Kind.WHOLE && key.season == null && key.number?.compareTo(next) == 0
                },
                if (byNumber) stamp(source, destination, sameSource) else emptyList(),
            )
            return ChapterMovePlan(review, matches, source, expected)
        }

        /** Bind consent to both lists, not just counts. Ignore reorder and unrelated refresh timestamps. */
        private fun stamp(source: List<Chapter>, destination: List<Chapter>, sameSource: Boolean): List<Byte> {
            val digest = MessageDigest.getInstance("SHA-256")
            fun field(value: Any?) {
                val text = value?.toString()
                digest.update("${text?.length ?: -1}:".toByteArray())
                if (text != null) digest.update(text.toByteArray())
            }
            field(sameSource)
            for (list in listOf(source, destination)) {
                field(list.size)
                for (row in list.sortedBy { it.id }) {
                    field(row.mangaId)
                    field(row.id)
                    field(row.name)
                    field(row.chapterNumber)
                    field(row.url)
                    field(row.scanlator)
                    field(row.read)
                    field(row.bookmark)
                    field(row.lastPageRead)
                }
            }
            return digest.digest().toList()
        }
    }
}
// KMK <--
