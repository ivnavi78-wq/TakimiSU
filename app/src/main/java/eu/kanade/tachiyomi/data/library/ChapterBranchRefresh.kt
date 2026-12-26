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
internal class ChapterBranchRefresh {
    private val missing = AtomicReference<NotFoundStage>()

    fun observe(stage: NotFoundStage) {
        missing.set(stage)
    }

    suspend fun <T> fetch(
        loadChapters: suspend () -> T,
        reloadDetailsAndChapters: suspend () -> T,
    ): T {
        try {
            return loadChapters()
        } catch (error: HttpException) {
            if (error.code != 404 || missing.getAndSet(null) != NotFoundStage.CHAPTERS) throw error
        }
        currentCoroutineContext().ensureActive()
        return try {
            reloadDetailsAndChapters()
        } catch (error: HttpException) {
            if (error.code != 404 || missing.get() != NotFoundStage.CHAPTERS) throw error
            throw ChapterListMissing(error)
        }
    }
}

internal class ChapterListMissing(cause: HttpException) : IllegalStateException(
    "HTTP 404 · Не найден список глав ветки перевода",
    cause,
)
// KMK <--
