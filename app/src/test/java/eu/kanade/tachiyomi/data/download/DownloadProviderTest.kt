package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import io.mockk.every
import io.mockk.mockk
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.storage.service.StorageManager

class DownloadProviderTest {

    private val root = mockk<UniFile>()
    private val sourceDir = mockk<UniFile>()
    private val mangaDir = mockk<UniFile>()
    private val source = mockk<Source> {
        every { id } returns 42L
    }
    private val disabled = mockk<Preference<Boolean>> {
        every { get() } returns false
    }
    private val provider = DownloadProvider(
        context = mockk<Context>(),
        storageManager = mockk<StorageManager> {
            every { getDownloadsDirectory() } returns root
        },
        libraryPreferences = mockk<LibraryPreferences> {
            every { disallowNonAsciiFilenames() } returns disabled
        },
        downloadPreferences = mockk<DownloadPreferences> {
            every { includeChapterUrlHash() } returns disabled
        },
    )

    init {
        every { root.findFile(any()) } returns sourceDir
        every { sourceDir.findFile(any()) } returns mangaDir
        every { mangaDir.findFile(any()) } returns null
    }

    @Test
    fun `unrelated file does not mask an existing downloaded archive`() {
        val directoryName = provider.getChapterDirName("Chapter 1", null, "/chapter/1")
        val unrelated = mockk<UniFile> {
            every { isDirectory } returns false
            every { isFile } returns true
            every { name } returns directoryName
        }
        val archive = mockk<UniFile> {
            every { isDirectory } returns false
            every { isFile } returns true
            every { name } returns "$directoryName.cbz"
        }
        every { mangaDir.findFile(directoryName) } returns unrelated
        every { mangaDir.findFile("$directoryName.cbz") } returns archive

        assertSame(archive, provider.findChapterDir("Chapter 1", null, "/chapter/1", "Fixture", source))
    }

    @Test
    fun `unrelated file is not reported as a downloaded chapter`() {
        val directoryName = provider.getChapterDirName("Chapter 1", null, "/chapter/1")
        val unrelated = mockk<UniFile> {
            every { isDirectory } returns false
            every { isFile } returns true
            every { name } returns directoryName
        }
        every { mangaDir.findFile(directoryName) } returns unrelated

        assertNull(provider.findChapterDir("Chapter 1", null, "/chapter/1", "Fixture", source))
    }

    @Test
    fun `pending rename protects its chapter and aliases but not unrelated chapters`() {
        val affected = Chapter.create().copy(id = 1L, mangaId = 9L, url = "/chapter/1", name = "Renamed")
        val oldAlias = affected.copy(id = 2L, url = "/chapter/2", name = "OLD CHAPTER")
        val targetAlias = affected.copy(id = 3L, url = "/chapter/3")
        val unrelated = affected.copy(id = 4L, url = "/chapter/4", name = "Unrelated")
        val entry = DownloadRenameJournal.Entry(
            mangaId = 9L,
            sourceId = 42L,
            mangaUrl = "/fixture",
            mangaTitle = "Fixture",
            chapterId = affected.id,
            chapterUrl = affected.url,
            previousName = "Old chapter",
            previousScanlator = null,
            nextName = affected.name,
            nextScanlator = null,
            directoryUri = "content://fixture/manga",
            artifactUri = "content://fixture/artifact",
            artifactName = "Old chapter.cbz",
            artifactIsDirectory = false,
        )
        val chapters = listOf(affected, oldAlias, targetAlias, unrelated)

        assertEquals(setOf(1L, 2L, 3L), provider.protectedRenameChapterIds(chapters, listOf(entry)))
        assertEquals(emptySet<Long>(), provider.protectedRenameChapterIds(chapters, emptyList()))
        assertEquals(setOf(1L, 2L, 3L, 4L), provider.protectedRenameChapterIds(chapters, null))
    }
}
