package mihon.domain.source.interactor

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate

class RemoteMetadataChangeTest {
    private val manga = Manga.create().copy(
        id = 12L,
        ogTitle = "Title",
        ogAuthor = "Author",
        ogThumbnailUrl = "https://example.invalid/cover",
        initialized = true,
    )

    @Test
    fun `absent fields and identical original metadata need no write`() {
        assertFalse(hasRemoteMetadataChange(manga, MangaUpdate(id = manga.id)))
        assertFalse(
            hasRemoteMetadataChange(
                manga,
                MangaUpdate(id = manga.id, title = manga.ogTitle, author = manga.ogAuthor, initialized = true),
            ),
        )
    }

    @Test
    fun `real changes and explicit cover invalidation remain writes`() {
        assertTrue(hasRemoteMetadataChange(manga, MangaUpdate(id = manga.id, title = "New title")))
        assertTrue(hasRemoteMetadataChange(manga, MangaUpdate(id = manga.id, coverLastModified = 123L)))
        assertTrue(hasRemoteMetadataChange(manga, MangaUpdate(id = manga.id, thumbnailUrl = "new-cover")))
        assertTrue(hasRemoteMetadataChange(manga.copy(initialized = false), MangaUpdate(id = manga.id, initialized = true)))
    }
}
