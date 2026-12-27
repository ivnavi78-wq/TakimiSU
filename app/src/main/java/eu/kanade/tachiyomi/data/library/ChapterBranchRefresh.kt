package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.LibraryCallCancellation.NotFoundStage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.util.concurrent.atomic.AtomicReference

// KMK -->
/**
 * ReManga caches translation branch IDs across requests. Only an observed 404 from its chapter
 * endpoint justifies reloading the branch map. A title 404, a login message, 429 or a timeout
 * must propagate immediately. Both attempts share the original title deadline.
 */
internal class ChapterBranchRefresh(
    private val legacy: Boolean = false,
    private val detailsRequested: Boolean = false,
) {
    private val missing = AtomicReference<NotFoundStage>()

    fun observe(stage: NotFoundStage) {
        missing.set(stage)
    }

    // 1.4.116 uses a plain Exception for this endpoint. Reject extension wrappers,
    // login hints and other codes. Coroutine debugging can copy that exact exception
    // at a dispatcher boundary, retaining the original as its only cause.
    private fun legacyChapter404(error: Exception): Boolean {
        if (error.javaClass != Exception::class.java || error.message != "HTTP error 404") return false
        val original = error.cause ?: return true
        return original.javaClass == Exception::class.java && original.cause == null &&
            original.message == error.message && error.stackTrace.any { it.className == "_COROUTINE._BOUNDARY" }
    }

    private fun isChapterList404(error: Exception): Boolean {
        if (missing.getAndSet(null) != NotFoundStage.CHAPTERS) return false
        return if (legacy) {
            legacyChapter404(error)
        } else {
            error is HttpException && error.code == 404
        }
    }

    suspend fun <T> fetch(
        loadChapters: suspend () -> T,
        reloadDetailsAndChapters: suspend () -> T,
    ): T {
        try {
            return loadChapters()
        } catch (error: Exception) {
            if (!isChapterList404(error)) throw error
            // A full card refresh already loaded the branch map. Do not repeat it.
            if (detailsRequested) throw ChapterListMissing(error)
        }
        currentCoroutineContext().ensureActive()
        return try {
            reloadDetailsAndChapters()
        } catch (error: Exception) {
            if (!isChapterList404(error)) throw error
            throw ChapterListMissing(error)
        }
    }
}

internal class ChapterListMissing(cause: Exception) : IllegalStateException(
    "HTTP 404 · Не найден список глав ветки перевода",
    cause,
)
// KMK <--
