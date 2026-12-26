package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate

// KMK -->
internal suspend fun Source.serializedMangaUpdate(
    manga: SManga,
    chapters: List<SChapter>,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
): SMangaUpdate = MangaUpdateAccess.run(this, manga.url) {
    getMangaUpdate(manga, chapters, fetchDetails, fetchChapters)
}
// KMK <--
