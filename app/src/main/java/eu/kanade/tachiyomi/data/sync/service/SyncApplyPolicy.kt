package eu.kanade.tachiyomi.data.sync.service

import tachiyomi.domain.manga.model.Manga

/** Local state expected at the start of an individual restore transaction. */
internal object SyncApplyPolicy {
    private fun state(manga: Manga?): List<Any?>? = manga?.let {
        listOf(
            it.id, it.source, it.url, it.favorite, it.favoriteModifiedAt, it.version, it.dateAdded,
            it.ogTitle, it.ogArtist, it.ogAuthor, it.ogDescription, it.ogGenre, it.ogStatus,
            it.ogThumbnailUrl, it.viewerFlags, it.chapterFlags, it.initialized, it.updateStrategy,
            it.notes, it.memo,
        )
    }

    fun requireUnchanged(expected: Manga?, actual: Manga?) {
        // Exclude scheduler and timestamp bookkeeping, as in the pre-upload guard.
        check(state(expected) == state(actual)) { "Local manga changed during sync apply; retry required" }
    }

    fun requireUnchangedCategories(expected: List<Long>, actual: List<Long>) {
        check(expected.sorted() == actual.sorted()) { "Local category links changed during sync apply; retry required" }
    }
}
