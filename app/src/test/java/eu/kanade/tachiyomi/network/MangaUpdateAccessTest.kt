package eu.kanade.tachiyomi.network

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Test

// KMK -->
class MangaUpdateAccessTest {
    @Test
    fun sameUrlWaitsForPreviousCallOnlyOnTheSameInstance() = runTest {
        val source = Any()
        val first = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val blocked = async {
            MangaUpdateAccess.serialize(source, "/series") {
                first.complete(Unit)
                release.await()
                "details"
            }
        }
        first.await()
        val follower = async { MangaUpdateAccess.serialize(source, "/series") { "chapters" } }
        yield()
        check(!follower.isCompleted)
        check(MangaUpdateAccess.serialize(source, "/other") { true })
        check(MangaUpdateAccess.serialize(Any(), "/series") { true })
        release.complete(Unit)
        check(blocked.await() == "details" && follower.await() == "chapters")
    }

    @Test
    fun cancelledWaiterNeverStartsAndOwnerFailureReleasesTheKey() = runTest {
        val source = Any()
        val owner = async { MangaUpdateAccess.serialize(source, "/same") { awaitCancellation() } }
        yield()
        val waiter = async { MangaUpdateAccess.serialize(source, "/same") { error("Unexpected call") } }
        yield()
        waiter.cancelAndJoin()
        owner.cancelAndJoin()
        val error = runCatching { MangaUpdateAccess.serialize(source, "/same") { error("failed") } }.exceptionOrNull()
        check(error?.message == "failed")
        check(MangaUpdateAccess.serialize(source, "/same") { true })
    }

    @Test
    fun onlyTheExactRemangaPlaceholderIsRejected() {
        val hint = "Для просмотра контента необходима авторизация через WebView🌎"
        check(MangaUpdateAccess.unavailableDetails(MangaUpdateAccess.REMANGA, hint + "\uFE0E"))
        check(!MangaUpdateAccess.unavailableDetails(MangaUpdateAccess.REMANGA, "Сюжет. $hint"))
        check(!MangaUpdateAccess.unavailableDetails("another", hint))
        check(!MangaUpdateAccess.unavailableDetails(MangaUpdateAccess.REMANGA, null))
    }
}
// KMK <--
