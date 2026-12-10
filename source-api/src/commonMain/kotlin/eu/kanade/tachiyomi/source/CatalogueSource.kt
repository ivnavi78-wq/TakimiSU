package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import rx.Observable
import tachiyomi.core.common.util.lang.awaitSingle
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

interface CatalogueSource : Source {

    /**
     * An ISO 639-1 compliant language code (two letters in lower case).
     */
    override val lang: String

    @Suppress("DEPRECATION")
    override suspend fun getPopularManga(page: Int): MangasPage = fetchPopularManga(page).awaitSingle()

    @Suppress("DEPRECATION")
    override suspend fun getLatestUpdates(page: Int): MangasPage = fetchLatestUpdates(page).awaitSingle()

    @Suppress("DEPRECATION")
    override suspend fun getSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): MangasPage = fetchSearchManga(page, query, filters).awaitSingle()

    @Suppress("DEPRECATION")
    override suspend fun getMangaUpdate(
        manga: SManga,
        chapters: List<SChapter>,
        fetchDetails: Boolean,
        fetchChapters: Boolean,
    ): SMangaUpdate = coroutineScope {
        val plan = coroutineContext[CatalogueUpdatePlan]
        suspend fun details() = plan.measure(CatalogueUpdatePlan.Part.DETAILS) { fetchMangaDetails(manga).awaitSingle() }
        suspend fun chapterList() = plan.measure(CatalogueUpdatePlan.Part.CHAPTERS) { fetchChapterList(manga).awaitSingle() }

        if (plan?.detailsFirst == true && fetchDetails && fetchChapters) {
            val updated = details()
            SMangaUpdate(updated, chapterList())
        } else {
            val asyncManga = if (fetchDetails) async { details() } else null
            val asyncChapters = if (fetchChapters) async { chapterList() } else null
            SMangaUpdate(asyncManga?.await() ?: manga, asyncChapters?.await() ?: chapters)
        }
    }

    @Suppress("DEPRECATION")
    override suspend fun getPageList(chapter: SChapter): List<Page> = fetchPageList(chapter).awaitSingle()

    /**
     * Returns an observable containing a page with a list of manga.
     *
     * @param page the page number to retrieve.
     */
    @Deprecated("Use the suspend API instead", ReplaceWith("getPopularManga"))
    fun fetchPopularManga(page: Int): Observable<MangasPage> = throw UnsupportedOperationException()

    /**
     * Returns an observable containing a page with a list of manga.
     *
     * @param page the page number to retrieve.
     * @param query the search query.
     * @param filters the list of filters to apply.
     */
    @Deprecated("Use the suspend API instead", ReplaceWith("getSearchManga"))
    fun fetchSearchManga(
        page: Int,
        query: String,
        filters: FilterList,
    ): Observable<MangasPage> = throw UnsupportedOperationException()

    /**
     * Returns an observable containing a page with a list of latest manga updates.
     *
     * @param page the page number to retrieve.
     */
    @Deprecated("Use the suspend API instead", ReplaceWith("getLatestUpdates"))
    fun fetchLatestUpdates(page: Int): Observable<MangasPage> = throw UnsupportedOperationException()
}

/** Operation-local settings for the default catalogue update; custom combined updates remain opaque. */
class CatalogueUpdatePlan(
    val detailsFirst: Boolean,
    internal val record: ((Part, Long, Exception?) -> Unit)?,
) : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CatalogueUpdatePlan>
    enum class Part { DETAILS, CHAPTERS }
}

private suspend fun <T> CatalogueUpdatePlan?.measure(part: CatalogueUpdatePlan.Part, block: suspend () -> T): T {
    val report = this?.record ?: return block()
    val start = kotlin.time.TimeSource.Monotonic.markNow()
    var failure: Exception? = null
    try {
        return block()
    } catch (e: Exception) {
        failure = e
        throw e
    } finally {
        report(part, start.elapsedNow().inWholeMilliseconds, failure)
    }
}
