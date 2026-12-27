package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.data.library.ChapterBranchRefresh
import eu.kanade.tachiyomi.source.CatalogueUpdatePlan
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.withContext
import java.io.IOException

// KMK -->
/** Only the two known ReManga implementations have a verified branch cache and error format. */
internal fun Source.chapterBranchRefresh(fetchDetails: Boolean, fetchChapters: Boolean): ChapterBranchRefresh? {
    if (!fetchChapters || javaClass.name != MangaUpdateAccess.REMANGA) return null
    return when (javaClass.superclass?.name) {
        MangaUpdateAccess.KEI_SOURCE -> ChapterBranchRefresh(detailsRequested = fetchDetails)
        HttpSource::class.java.name -> ChapterBranchRefresh(legacy = true, detailsRequested = fetchDetails)
        else -> null
    }
}

/** Hold one URL slot for both attempts. The caller owns the timeout and the initial permit. */
internal suspend fun Source.withSerializedUpdate(
    url: String,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
    priority: SourceRequestPriority,
    request: suspend (details: Boolean) -> SMangaUpdate,
): SMangaUpdate = MangaUpdateAccess.run(this, url) {
    val branch = chapterBranchRefresh(fetchDetails, fetchChapters) ?: return@run request(fetchDetails)
    suspend fun loadDetailsFirst(): SMangaUpdate =
        withContext(CatalogueUpdatePlan(detailsFirst = true, record = null)) { request(true) }

    LibraryCallCancellation.duringFetch(onNotFound = branch::observe) {
        branch.fetch(
            loadChapters = { if (fetchDetails) loadDetailsFirst() else request(false) },
            reloadDetailsAndChapters = {
                SourceRateLimiter.withPermitOrDefer(id, priority) {
                    try {
                        val refreshed = loadDetailsFirst()
                        check(refreshed.manga.url == url) { "Chapter refresh changed the requested URL" }
                        refreshed
                    } catch (error: IOException) {
                        // Radar normally retries I/O once. Never restart an already retried branch lookup.
                        throw IllegalStateException("Chapter branch refresh failed", error)
                    }
                }
            },
        )
    }
}

internal suspend fun Source.serializedMangaUpdate(
    manga: SManga,
    chapters: List<SChapter>,
    fetchDetails: Boolean,
    fetchChapters: Boolean,
    priority: SourceRequestPriority = SourceRequestPriority.USER_ACTION,
): SMangaUpdate = withSerializedUpdate(manga.url, fetchDetails, fetchChapters, priority) { details ->
    // A branch refresh must not mutate an already verified suggestion in the caller's list.
    val input = if (details && !fetchDetails) manga.copy() else manga
    getMangaUpdate(input, chapters, details, fetchChapters)
}
// KMK <--
