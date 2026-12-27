package eu.kanade.tachiyomi.extension.ru.remanga

import android.os.SystemClock
import eu.kanade.tachiyomi.data.library.ChapterListMissing
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.network.serializedMangaUpdate
import eu.kanade.tachiyomi.source.CatalogueUpdatePlan
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import mihon.domain.source.interactor.UpdateMangaFromRemote
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

// KMK -->
/** Test-only legacy source with the production class hierarchy. All HTTP stays on loopback. */
private class Remanga(override val baseUrl: String) : HttpSource() {
    override val id = System.nanoTime()
    override val name = "Test"
    override val lang = "ru"
    override val supportsLatest = false
    override val client = OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
        .eventListenerFactory(LibraryCallCancellation)
        .callTimeout(4, TimeUnit.SECONDS)
        .build()
    val attempts = mutableListOf<Boolean>()
    var path = "/api/v2/titles/chapters/?branch_id=12"
    var afterResponse: (Int) -> Unit = {}
    var onDetails: (SManga) -> Unit = {}

    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate {
        check(fetchChapters)
        attempts += fetchDetails
        if (fetchDetails) {
            check(currentCoroutineContext()[CatalogueUpdatePlan]?.detailsFirst == true)
            onDetails(manga)
        }
        val status = client.newCall(Request.Builder().url(baseUrl + path).build()).execute().use { it.code }
        afterResponse(status)
        if (status != 200) throw Exception("HTTP error $status")
        return SMangaUpdate(manga, listOf(SChapter.create().apply { url = "/fresh" }))
    }

    suspend fun probe(manga: SManga = SManga("/series", "Original"), full: Boolean = false) =
        serializedMangaUpdate(manga, emptyList(), full, true, SourceRequestPriority.BACKGROUND)
}

class SerializedMangaUpdateTest {
    private fun scenario(vararg codes: Int, run: suspend (Remanga) -> Unit) {
        MockWebServer().use { server ->
            for (code in codes) server.enqueue(MockResponse.Builder().code(code).build())
            server.start(InetAddress.getByName("127.0.0.1"), 0)
            mockkStatic(SystemClock::class) {
                every { SystemClock.elapsedRealtime() } answers { System.nanoTime() / 1_000_000L }
                runBlocking { run(Remanga("http://127.0.0.1:${server.port}")) }
            }
            check(server.requestCount == codes.size)
        }
    }

    @Test
    fun missingBranchReloadsOnceAndKeepsTheSuggestion() = scenario(404, 200) { source ->
        val suggestion = SManga("/series", "Original")
        source.onDetails = { it.title = "Updated" }
        val result = source.probe(suggestion)
        check(source.attempts == listOf(false, true))
        check(result.chapters.single().url == "/fresh" && suggestion.title == "Original")
    }

    @Test
    fun migrationPreparesRecoveredListWithoutApplyingLocalWrites() = scenario(404, 200) { source ->
        val owner = Manga.create().copy(id = 1L, source = source.id, url = "/series", ogTitle = "Original")
        val updater = UpdateMangaFromRemote(
            sourceManager = mockk { every { get(owner.source) } returns source },
            chapterRepository = mockk { coEvery { getChapterByMangaId(any(), any()) } returns emptyList() },
            mangaRepository = mockk { coEvery { getMangaByIdOrNull(owner.id) } returns owner },
            syncChaptersWithSource = mockk(),
            coverCache = mockk(),
            libraryPreferences = mockk(),
            downloadManager = mockk(),
        )
        val prepared = updater.prepareMigrationRefresh(source, owner) {}
        check(prepared.update.chapters.single().url == "/fresh" && source.attempts == listOf(false, true))
    }

    @Test
    fun aFreshCardOrAnotherEndpointDoesNotStartASecondRequest() {
        scenario(404) { source ->
            check(runCatching { source.probe(full = true) }.exceptionOrNull() is ChapterListMissing)
        }
        for (status in listOf(401, 403, 404, 429, 503)) {
            scenario(status) { source ->
                if (status == 404) source.path = "/api/v2/titles/series/"
                val failure = runCatching { source.probe() }.exceptionOrNull()
                check(failure?.message == "HTTP error $status" && source.attempts == listOf(false))
            }
        }
    }

    @Test
    fun cooldownAndInterruptedRecoveryCannotReopenTheBranch() {
        scenario(404) { source ->
            source.afterResponse = { SourceRateLimiter.onResponseCode(source.id, 429) }
            check(runCatching { source.probe() }.exceptionOrNull() is SourceRateLimiter.SourceCooldownException)
        }
        scenario(404) { source ->
            val interrupted = IOException("interrupted")
            source.onDetails = { throw interrupted }
            val failure = runCatching { source.probe() }.exceptionOrNull()
            check(failure is IllegalStateException && generateSequence<Throwable>(failure) { it.cause }.take(5).any { it === interrupted })
        }
        scenario(404, 404) { source ->
            check(runCatching { source.probe() }.exceptionOrNull() is ChapterListMissing)
        }
        scenario(404, 200) { source ->
            source.onDetails = { it.url = "/another" }
            check(runCatching { source.probe() }.exceptionOrNull()?.message == "Chapter refresh changed the requested URL")
        }
    }
}
// KMK <--
