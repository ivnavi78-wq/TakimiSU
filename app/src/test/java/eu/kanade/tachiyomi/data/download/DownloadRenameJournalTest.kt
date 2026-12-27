package eu.kanade.tachiyomi.data.download

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

class DownloadRenameJournalTest {
    // KMK -->
    @Test
    fun requiresEveryByteOfTheRecordedArchive() = runTest {
        val bytes = ByteArray(128 * 1024 + 1) { it.toByte() }
        val hash = checkNotNull(archiveDigest(bytes.size.toLong()) { bytes.inputStream() })
        val changed = bytes.copyOf().apply { this[size / 2]++ }
        check(hash != archiveDigest(bytes.size.toLong()) { changed.inputStream() })
        check(archiveDigest(bytes.size + 1L) { bytes.inputStream() } == null)
        check(archiveDigest(bytes.size - 1L) { bytes.inputStream() } == null)
        check(archiveDigest(0L) { error("no content") } == null)
    }
    // KMK <--

    private val entry = DownloadRenameJournal.Entry(
        mangaId = 1L,
        sourceId = 42L,
        mangaUrl = "/fixture",
        mangaTitle = "Fixture",
        chapterId = 2L,
        chapterUrl = "/chapter/2",
        previousName = "Old chapter",
        previousScanlator = null,
        nextName = "New chapter",
        nextScanlator = "Group",
        directoryUri = "content://fixture/manga",
        artifactUri = "content://fixture/artifact",
        artifactName = "Old chapter.cbz",
        artifactIsDirectory = false,
    )

    @Test
    fun `intent retains exact owner and separates precommit from committed metadata`() {
        val manga = Manga.create().copy(id = 1L, source = 42L, url = "/fixture", ogTitle = "Fixture")
        val previous = Chapter.create().copy(id = 2L, mangaId = 1L, url = "/chapter/2", name = "Old chapter")
        val next = previous.copy(name = "New chapter", scanlator = "Group")

        assertTrue(entry.matchesOwner(manga))
        assertFalse(entry.matchesOwner(manga.copy(source = 43L)))
        assertFalse(entry.matchesOwner(manga.copy(ogTitle = "Other")))
        assertTrue(entry.matchesPrevious(previous))
        assertFalse(entry.matchesNext(previous))
        assertTrue(entry.matchesNext(next))
        assertFalse(entry.matchesNext(next.copy(url = "/other")))
        assertFalse(entry.matchesNext(next.copy(mangaId = 3L)))
    }

    @Test
    fun `duplicate chapter and physical artifact claims are rejected`() {
        assertTrue(DownloadRenameJournal.validEntries(listOf(entry)))
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry, entry.copy(nextName = "Other"))))
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry, entry.copy(chapterId = 3L))))
        val alias = entry.copy(chapterId = 3L, artifactUri = "content://fixture/other", artifactName = "OLD CHAPTER.cbz")
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry, alias)))
    }

    @Test
    fun `invalid path components are not accepted as rename evidence`() {
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry.copy(artifactName = "../other.cbz"))))
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry.copy(artifactName = ".."))))
        assertFalse(DownloadRenameJournal.validEntries(listOf(entry.copy(artifactUri = ""))))
    }

    @Test
    fun `observed artifact requires exact directory name uri and file type`() {
        assertTrue(entry.matchesArtifact(entry.directoryUri, entry.artifactName, entry.artifactUri, false, true))
        assertFalse(entry.matchesArtifact("content://fixture/other", entry.artifactName, entry.artifactUri, false, true))
        assertFalse(entry.matchesArtifact(entry.directoryUri, "OLD CHAPTER.cbz", entry.artifactUri, false, true))
        assertFalse(entry.matchesArtifact(entry.directoryUri, entry.artifactName, "content://fixture/other", false, true))
        assertFalse(entry.matchesArtifact(entry.directoryUri, entry.artifactName, entry.artifactUri, true, false))
        assertFalse(entry.matchesArtifact(entry.directoryUri, entry.artifactName, entry.artifactUri, false, false))
    }

    @Test
    fun `directory evidence cannot authorize a regular file or ambiguous type`() {
        val directory = entry.copy(artifactName = "Old chapter", artifactIsDirectory = true)
        assertTrue(directory.matchesArtifact(directory.directoryUri, directory.artifactName, directory.artifactUri, true, false))
        assertFalse(directory.matchesArtifact(directory.directoryUri, directory.artifactName, directory.artifactUri, false, true))
        assertFalse(directory.matchesArtifact(directory.directoryUri, directory.artifactName, directory.artifactUri, true, true))
    }

    // KMK -->
    @Test
    fun `same URI cannot authorize a replaced archive or a legacy intent without metadata`() {
        val stamped = entry.copy(archiveLength = 512, archiveModified = 1000)
        val restored = Json.decodeFromString<DownloadRenameJournal.Entry>(Json.encodeToString(stamped))
        assertTrue(restored.matchesArchive(512, 1000))
        assertFalse(restored.matchesArchive(1024, 1000))
        assertFalse(restored.matchesArchive(512, 1001))
        assertFalse(entry.matchesArchive(512, 1000))
        assertFalse(entry.copy(archiveLength = 0, archiveModified = 0).matchesArchive(0, 0))
        assertFalse(stamped.copy(artifactIsDirectory = true).matchesArchive(512, 1000))
    }
    // KMK <--

    @Test
    fun `journal serialization preserves the observed artifact identity`() {
        val encoded = Json.encodeToString(listOf(entry))
        val decoded = Json.decodeFromString<List<DownloadRenameJournal.Entry>>(encoded)
        assertEquals(listOf(entry), decoded)
        assertTrue(DownloadRenameJournal.validEntries(decoded))
    }
}
