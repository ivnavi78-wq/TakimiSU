package mihon.domain.source.interactor

import eu.kanade.domain.chapter.interactor.SyncChaptersWithSource
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.all.MergedSource
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager

class UpdateMangaFromRemoteTest {

    // A manga whose user has set a custom cover URL: `thumbnailUrl` returns it, `ogThumbnailUrl` is the source's
    private val manga: Manga = spyk(
        Manga.create().copy(id = 1L, source = 2L, url = "/manga/1", ogTitle = "Title", ogThumbnailUrl = SOURCE_URL),
    ).also { every { it.thumbnailUrl } returns CUSTOM_URL }

    private val mangaUpdate = slot<MangaUpdate>()
    private val mangaRepository = mockk<MangaRepository> {
        coEvery { update(capture(mangaUpdate)) } returns true
        coEvery { getMangaById(any()) } returns manga
        coEvery { getMangaByIdOrNull(any()) } returns manga
    }
    private val chapterRepository = mockk<ChapterRepository> {
        coEvery { getChapterByMangaId(any(), any()) } returns emptyList()
    }
    private val syncChaptersWithSource = mockk<SyncChaptersWithSource> {
        coEvery { await(any(), any(), any(), any(), any()) } returns emptyList()
    }
    private val coverCache = mockk<CoverCache>(relaxed = true)

    private val sourceManager = mockk<SourceManager>()

    private val downloadManager = mockk<DownloadManager>(relaxed = true)

    private val updateMangaFromRemote = UpdateMangaFromRemote(
        sourceManager = sourceManager,
        chapterRepository = chapterRepository,
        mangaRepository = mangaRepository,
        syncChaptersWithSource = syncChaptersWithSource,
        coverCache = coverCache,
        libraryPreferences = mockk(relaxed = true),
        downloadManager = downloadManager,
    )

    @Test
    fun `toSManga passes the source cover URL, not the custom one`() {
        manga.toSManga().thumbnail_url shouldBe SOURCE_URL
    }

    @Test
    fun `update without details keeps the source cover URL and the cover cache`() = runBlocking<Unit> {
        // Like a source that skips the details request: it hands back the SManga it was given
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), false, true) } answers { SMangaUpdate(firstArg(), secondArg()) }
        }

        updateMangaFromRemote(source, manga, fetchDetails = false, fetchChapters = true).isSuccess shouldBe true

        mangaUpdate.captured.thumbnailUrl shouldBe SOURCE_URL
        mangaUpdate.captured.coverLastModified shouldBe null
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
    }

    @Test
    fun `update with details stores the new source cover URL`() = runBlocking<Unit> {
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), true, true) } answers {
                val details = SManga.create().apply {
                    url = manga.url
                    title = "Title"
                    thumbnail_url = NEW_SOURCE_URL
                }
                SMangaUpdate(details, secondArg())
            }
        }

        updateMangaFromRemote(source, manga, fetchDetails = true, fetchChapters = true).isSuccess shouldBe true

        mangaUpdate.captured.thumbnailUrl shouldBe NEW_SOURCE_URL
    }

    // KMK -->
    @Test
    fun `bulk cover refresh saves merged details without processing chapters or downloads`() = runBlocking<Unit> {
        val source = mockk<MergedSource>()
        val details = SManga.create().apply {
            title = "Renamed title"
            author = "Updated author"
            thumbnail_url = NEW_SOURCE_URL
        }
        coEvery { source.getMangaUpdate(any(), emptyList(), true, false) } returns
            SMangaUpdate(details, listOf(mockk()))

        updateMangaFromRemote.refreshLibraryCover(source, manga)

        mangaUpdate.captured.thumbnailUrl shouldBe NEW_SOURCE_URL
        mangaUpdate.captured.coverLastModified shouldBe null
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
        mangaUpdate.captured.author shouldBe "Updated author"
        mangaUpdate.captured.title shouldBe null
        coVerify(exactly = 0) { source.fetchChaptersAndSync(any(), any()) }
        coVerify(exactly = 0) { chapterRepository.getChapterByMangaId(any(), any()) }
        coVerify(exactly = 0) { syncChaptersWithSource.await(any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { downloadManager.renameManga(any(), any()) }
    }

    @Test
    fun `failed source cover write preserves the image and a successful retry invalidates it once`() = runBlocking<Unit> {
        val title = manga.copy()
        val source = mockk<Source>()
        val details = SManga.create().apply { thumbnail_url = NEW_SOURCE_URL }
        coEvery { source.getMangaUpdate(any(), emptyList(), true, false) } returns SMangaUpdate(details, emptyList())
        coEvery { mangaRepository.update(any()) } returnsMany listOf(false, true)
        val failure = runCatching { updateMangaFromRemote.refreshLibraryCover(source, title) }.exceptionOrNull()
        (failure is IllegalStateException) shouldBe true
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
        updateMangaFromRemote.refreshLibraryCover(source, title)
        verify(exactly = 1) { coverCache.deleteFromCache(title, false) }
    }

    @Test
    fun `library chapters only keeps metadata untouched even when returned by the extension`() = runBlocking<Unit> {
        val source = mockk<Source> {
            coEvery { getMangaUpdate(any(), any(), false, true) } answers {
                SMangaUpdate(
                    SManga.create().apply {
                        title = "Unexpected"
                        thumbnail_url = NEW_SOURCE_URL
                    },
                    secondArg(),
                )
            }
        }
        updateMangaFromRemote.refreshLibraryChapters(source, manga, false, 0L to 0L, eu.kanade.tachiyomi.data.library.LibraryFetchBudget(0L), {}).getOrThrow()
        coVerify(exactly = 0) { mangaRepository.update(any()) }
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
        coVerify(exactly = 1) { syncChaptersWithSource.await(any(), any(), any(), any(), any()) }
    }

    private fun migrationSource(): Source {
        // Resolve spy getters before recording mock answers.
        val sourceId = manga.source
        return mockk<Source> {
            every { id } returns sourceId
            coEvery { getMangaUpdate(any(), any(), false, true) } answers { SMangaUpdate(firstArg(), secondArg()) }
        }.also { source -> every { sourceManager.get(sourceId) } returns source }
    }

    private fun verifyNoWrites() {
        coVerify(exactly = 0) { mangaRepository.update(any()) }
        coVerify(exactly = 0) { syncChaptersWithSource.await(any(), any(), any(), any(), any()) }
        verify(exactly = 0) { coverCache.deleteFromCache(any(), any()) }
    }

    @Test
    fun `migration preparation does not apply host writes and valid snapshot applies once`() = runBlocking<Unit> {
        val prepared = updateMangaFromRemote.prepareMigrationRefresh(migrationSource(), manga) {}
        verifyNoWrites()
        updateMangaFromRemote.applyMigrationRefresh(prepared)
        coVerify(exactly = 1) { mangaRepository.update(any()) }
        coVerify(exactly = 1) { syncChaptersWithSource.await(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `cancelled migration preparation performs no host writes`() = runBlocking<Unit> {
        val source = migrationSource()
        coEvery { source.getMangaUpdate(any(), any(), false, true) } throws CancellationException("cancelled")
        val failure = runCatching { updateMangaFromRemote.prepareMigrationRefresh(source, manga) {} }.exceptionOrNull()
        (failure is CancellationException) shouldBe true
        verifyNoWrites()
    }

    @Test
    fun `changed target metadata prevents applying prepared migration refresh`() = runBlocking<Unit> {
        val prepared = updateMangaFromRemote.prepareMigrationRefresh(migrationSource(), manga) {}
        val mangaId = manga.id
        val changed = manga.copy(notes = "changed")
        coEvery { mangaRepository.getMangaByIdOrNull(mangaId) } returns changed
        val failure = runCatching { updateMangaFromRemote.applyMigrationRefresh(prepared) }.exceptionOrNull()
        (failure is IllegalStateException) shouldBe true
        failure?.message shouldBe "Migration target changed during fetch"
        verifyNoWrites()
    }

    @Test
    fun `changed target chapters prevent applying prepared migration refresh`() = runBlocking<Unit> {
        val prepared = updateMangaFromRemote.prepareMigrationRefresh(migrationSource(), manga) {}
        val mangaId = manga.id
        val chapter = Chapter.create().copy(id = 10, mangaId = mangaId, url = "/chapter")
        coEvery { chapterRepository.getChapterByMangaId(mangaId, false) } returns listOf(chapter)
        val failure = runCatching { updateMangaFromRemote.applyMigrationRefresh(prepared) }.exceptionOrNull()
        (failure is IllegalStateException) shouldBe true
        failure?.message shouldBe "Migration target chapters changed during fetch"
        verifyNoWrites()
    }

    @Test
    fun `replaced source prevents applying prepared migration refresh`() = runBlocking<Unit> {
        val prepared = updateMangaFromRemote.prepareMigrationRefresh(migrationSource(), manga) {}
        migrationSource()
        val failure = runCatching { updateMangaFromRemote.applyMigrationRefresh(prepared) }.exceptionOrNull()
        (failure is IllegalStateException) shouldBe true
        failure?.message shouldBe "Migration source changed during fetch"
        verifyNoWrites()
    }

    @Test
    fun `failed metadata write does not start migration chapter synchronization`() = runBlocking<Unit> {
        val prepared = updateMangaFromRemote.prepareMigrationRefresh(migrationSource(), manga) {}
        coEvery { mangaRepository.update(any()) } returns false
        val failure = runCatching { updateMangaFromRemote.applyMigrationRefresh(prepared) }.exceptionOrNull()
        (failure is IllegalStateException) shouldBe true
        failure?.message shouldBe "Remote details were not saved"
        coVerify(exactly = 0) { syncChaptersWithSource.await(any(), any(), any(), any(), any()) }
    }
    // KMK <--

    private companion object {
        const val SOURCE_URL = "https://source.example/cover.jpg"
        const val NEW_SOURCE_URL = "https://source.example/cover-v2.jpg"
        const val CUSTOM_URL = "https://custom.example/my-cover.jpg"
    }
}
