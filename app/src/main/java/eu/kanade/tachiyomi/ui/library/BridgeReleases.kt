package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
/** A bridge can be reconciled concurrently by the reader. Only persisted reads are evidence. */
internal suspend fun unreadAfterBridge(
    primaryId: Long,
    unread: List<Chapter>,
    reconcile: suspend () -> Set<Chapter>,
    readBack: suspend () -> List<Chapter>,
): List<Chapter> {
    // One local retry. The caller rechecks the original link, without repeating the network fetch.
    var committed = emptySet<Chapter>()
    for (attempt in 1..2) {
        currentCoroutineContext().ensureActive()
        try {
            committed = reconcile()
            break
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A failed response may follow a committed write. Always verify the primary below.
        }
    }
    currentCoroutineContext().ensureActive()
    if (unread.none { it.mangaId == primaryId }) return unread
    val snapshot = try {
        readBack()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // Never infer a read from a donor number or an unconfirmed write.
        committed
    }
    currentCoroutineContext().ensureActive()
    val confirmed = snapshot.asSequence().filter { it.mangaId == primaryId && it.read }.associateBy { it.id }
    return unread.filterNot { chapter ->
        val saved = confirmed[chapter.id] ?: return@filterNot false
        chapter.mangaId == primaryId && chapter.id > 0 && chapter.url.isNotBlank() &&
            chapter.url == saved.url && chapter.name == saved.name && chapter.scanlator == saved.scanlator &&
            chapter.chapterNumber == saved.chapterNumber
    }
}
// KMK <--
