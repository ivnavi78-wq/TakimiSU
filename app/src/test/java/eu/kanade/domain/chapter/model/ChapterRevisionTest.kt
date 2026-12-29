package eu.kanade.domain.chapter.model

import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import mihon.core.common.extensions.JsonObjectEmpty
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.data.chapter.ChapterMapper
import tachiyomi.domain.chapter.model.Chapter

// KMK -->
class ChapterRevisionTest {
    @Test
    fun `reader round trip keeps legacy bookmarks and explicit removals separate from progress`() {
        assertEquals(0L, Chapter.create().bookmarkVersion)
        for ((marked, revision) in listOf(true to 0L, true to 1L, false to 4_294_967_298L)) {
            val chapter = ChapterMapper.mapChapter(
                id = 1,
                mangaId = 2,
                url = "/one",
                name = "One",
                scanlator = null,
                read = false,
                bookmark = marked,
                lastPageRead = 8,
                chapterNumber = 1.0,
                sourceOrder = 0,
                dateFetch = 100,
                dateUpload = 90,
                lastModifiedAt = 200,
                version = 17,
                isSyncing = 0,
                memo = JsonObjectEmpty,
                bookmarkVersion = revision,
            )
            assertEquals(revision, chapter.bookmarkVersion)
            assertEquals(17L, chapter.version)
            assertEquals(chapter, chapter.toDbChapter().toDomainChapter())
        }
    }
}
// KMK <--
