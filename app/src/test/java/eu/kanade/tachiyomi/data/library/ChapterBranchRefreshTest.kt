package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.LibraryCallCancellation.NotFoundStage
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

// KMK -->
class ChapterBranchRefreshTest {
    @Test
    fun onlyObservedMissingChapterListsCanReloadBranches() = runTest {
        for (stage in NotFoundStage.entries + listOf(null)) {
            for (code in listOf(401, 403, 404, 429, 503)) {
                val branch = ChapterBranchRefresh()
                val failure = HttpException(code)
                var probes = 0
                val value = runCatching {
                    branch.fetch(
                        loadChapters = {
                            if (stage != null) branch.observe(stage)
                            throw failure
                        },
                        reloadDetailsAndChapters = { ++probes },
                    )
                }
                if (code == 404 && stage == NotFoundStage.CHAPTERS) {
                    check(value.getOrThrow() == 1)
                } else {
                    check(probes == 0 && value.exceptionOrNull() === failure)
                }
            }
        }
    }

    @Test
    fun aMissingBranchCannotRemoveTheTitleOrTriggerAnUnboundedRetry() = runTest {
        for (next in listOf(NotFoundStage.CHAPTERS, NotFoundStage.TITLE, null)) {
            val branch = ChapterBranchRefresh()
            val second = HttpException(404)
            var attempts = 0
            val error = runCatching {
                branch.fetch<Unit>(
                    loadChapters = {
                        attempts++
                        branch.observe(NotFoundStage.CHAPTERS)
                        throw HttpException(404)
                    },
                    reloadDetailsAndChapters = {
                        attempts++
                        if (next != null) branch.observe(next)
                        throw second
                    },
                )
            }.exceptionOrNull()
            check(attempts == 2)
            if (next == NotFoundStage.CHAPTERS) check(error is ChapterListMissing) else check(error === second)
        }
    }
}
// KMK <--
