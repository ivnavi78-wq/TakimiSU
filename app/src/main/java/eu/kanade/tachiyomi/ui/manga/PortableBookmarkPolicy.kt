package eu.kanade.tachiyomi.ui.manga

import tachiyomi.domain.chapter.model.Chapter

/** Physical page positions must not be guessed from a logical chapter number or title. */
internal object PortableBookmarkPolicy {
    class Index internal constructor(
        private val unique: Map<String, Chapter>,
    ) {
        // KMK -->
        fun resolve(bookmark: PortablePageBookmark): Chapter? {
            if (bookmark.chapterUrl.isBlank() || bookmark.pageIndex < 0) return null
            val chapter = unique[bookmark.chapterUrl] ?: return null
            val group = bookmark.chapterScanlator ?: return chapter
            return chapter.takeIf { it.scanlator.orEmpty().trim() == group.trim() }
        }
        // KMK <--
    }

    fun index(mangaId: Long, chapters: List<Chapter>): Index {
        if (mangaId <= 0L) return Index(emptyMap())
        val unique = mutableMapOf<String, Chapter>()
        val ambiguous = mutableSetOf<String>()
        for (chapter in chapters) {
            if (chapter.id <= 0L || chapter.mangaId != mangaId || chapter.url.isBlank()) continue
            if (chapter.url in ambiguous) continue
            if (unique.putIfAbsent(chapter.url, chapter) != null) {
                unique.remove(chapter.url)
                ambiguous += chapter.url
            }
        }
        return Index(unique)
    }

    fun resolve(bookmark: PortablePageBookmark, mangaId: Long, chapters: List<Chapter>): Chapter? =
        index(mangaId, chapters).resolve(bookmark)
}
