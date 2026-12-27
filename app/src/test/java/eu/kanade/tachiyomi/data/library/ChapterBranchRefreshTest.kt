package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.network.LibraryCallCancellation.NotFoundStage
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

// KMK -->
class ChapterBranchRefreshTest {
    @Test
    fun fullCardRefreshNeverFetchesTheSameDetailsTwice() = runTest {
        for (legacy in listOf(false, true)) {
            for (stage in NotFoundStage.entries) {
                val branch = ChapterBranchRefresh(legacy = legacy, detailsRequested = true)
                val failure = if (legacy) Exception("HTTP error 404") else HttpException(404)
                val result = runCatching {
                    branch.fetch<Unit>(
                        loadChapters = {
                            branch.observe(stage)
                            throw failure
                        },
                        reloadDetailsAndChapters = { error("Duplicate card fetch") },
                    )
                }.exceptionOrNull()
                if (stage == NotFoundStage.CHAPTERS) {
                    check(result is ChapterListMissing && result.cause === failure)
                } else {
                    check(result === failure)
                }
            }
        }
    }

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
    fun legacyRetryRequiresBothAnExactPlainExceptionAndTheChapterEndpoint() = runTest {
        val plain = Exception("HTTP error 404")
        val failures = listOf(
            plain,
            Exception("HTTP error 404. Для просмотра контента необходима авторизация через WebView🌎"),
            Exception("HTTP error 404", HttpException(401)),
            Exception("HTTP error 404", Exception("HTTP error 404")),
            Exception("HTTP error 404", Exception("HTTP error 403")),
            Exception("HTTP error 404", Exception("HTTP error 429")),
            IllegalStateException("HTTP error 404"),
            Exception("HTTP error 429"),
            Exception("HTTP 404"),
            HttpException(404),
            kotlinx.coroutines.CancellationException("HTTP error 404"),
        )
        for (stage in NotFoundStage.entries + listOf(null)) {
            for (failure in failures) {
                val branch = ChapterBranchRefresh(legacy = true)
                var reloads = 0
                val result = runCatching {
                    branch.fetch(
                        loadChapters = {
                            if (stage != null) branch.observe(stage)
                            throw failure
                        },
                        reloadDetailsAndChapters = { ++reloads },
                    )
                }
                if (failure === plain && stage == NotFoundStage.CHAPTERS) {
                    check(reloads == 1 && result.getOrThrow() == 1)
                } else {
                    check(reloads == 0 && result.exceptionOrNull() === failure)
                }
            }
        }
        val modern = ChapterBranchRefresh()
        modern.observe(NotFoundStage.CHAPTERS)
        val result = runCatching { modern.fetch<Unit>({ throw plain }) { error("Unexpected retry") } }
        check(result.exceptionOrNull() === plain)
    }

    @Test
    fun legacyRetryNeedsFreshEvidenceAndPreservesLoginErrors() = runTest {
        val missing = Exception("HTTP error 404")
        val login = Exception("HTTP error 404. Please sign in")
        for (second in listOf(missing, login)) {
            for (stage in listOf(NotFoundStage.CHAPTERS, NotFoundStage.TITLE, null)) {
                val branch = ChapterBranchRefresh(legacy = true)
                var attempts = 0
                val error = runCatching {
                    branch.fetch<Unit>(
                        loadChapters = {
                            attempts++
                            branch.observe(NotFoundStage.CHAPTERS)
                            throw Exception("HTTP error 404")
                        },
                        reloadDetailsAndChapters = {
                            attempts++
                            if (stage != null) branch.observe(stage)
                            throw second
                        },
                    )
                }.exceptionOrNull()
                check(attempts == 2)
                if (stage == NotFoundStage.CHAPTERS && second === missing) {
                    check(error is ChapterListMissing && error.cause === missing)
                } else {
                    check(error === second)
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
