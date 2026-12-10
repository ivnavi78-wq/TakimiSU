package eu.kanade.tachiyomi.util

import com.hippo.unifile.UniFile
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.image.LocalCoverManager
import java.io.IOException

// KMK -->
class MangaCoverEditTest {

    @Test
    fun `missing local directory fails without publishing a cover metadata update`() {
        val manga = Manga.create().copy(id = 1L, source = LocalSource.ID, url = "/local", ogTitle = "Fixture")
        val coverManager = mockk<LocalCoverManager> {
            every { update(any(), any(), any()) } returns null
        }
        val updateManga = mockk<UpdateManga>()
        val coverCache = mockk<CoverCache>()

        byteArrayOf(1, 2, 3).inputStream().use { input ->
            assertThrows(IOException::class.java) {
                runBlocking { manga.editCover(coverManager, input, updateManga, coverCache) }
            }
        }

        coVerify(exactly = 0) { updateManga.awaitUpdateCoverLastModified(any()) }
        verify(exactly = 0) { coverCache.setCustomCoverToCache(any(), any()) }
    }

    @Test
    fun `rejected metadata update fails after either local or custom cover save`() {
        for (sourceId in listOf(LocalSource.ID, 1L)) {
            val mangaId = 1L
            val manga = if (sourceId == LocalSource.ID) {
                Manga.create().copy(id = mangaId, source = sourceId, url = "/cover", ogTitle = "Fixture")
            } else {
                mockk<Manga> {
                    every { id } returns mangaId
                    every { source } returns sourceId
                    every { favorite } returns true
                }
            }
            val file = mockk<UniFile>()
            val coverManager = mockk<LocalCoverManager> {
                every { update(any(), any(), any()) } returns file
            }
            val updateManga = mockk<UpdateManga> {
                coEvery { awaitUpdateCoverLastModified(mangaId) } returns false
            }
            val coverCache = mockk<CoverCache>(relaxed = true)

            byteArrayOf(1, 2, 3).inputStream().use { input ->
                assertThrows(IOException::class.java) {
                    runBlocking { manga.editCover(coverManager, input, updateManga, coverCache) }
                }
            }

            coVerify(exactly = 1) { updateManga.awaitUpdateCoverLastModified(mangaId) }
            verify(exactly = if (sourceId == LocalSource.ID) 1 else 0) { coverManager.update(any(), any(), any()) }
            verify(exactly = if (sourceId == LocalSource.ID) 0 else 1) { coverCache.setCustomCoverToCache(manga, any()) }
        }
    }
}
// KMK <--
