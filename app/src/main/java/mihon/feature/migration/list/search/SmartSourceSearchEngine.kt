package mihon.feature.migration.list.search

import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import kotlinx.coroutines.CancellationException
import eu.kanade.tachiyomi.network.interceptor.HostCooldownException
import eu.kanade.tachiyomi.source.model.SManga
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.manga.model.Manga

class SmartSourceSearchEngine(
    extraSearchParams: String?,
    private val strictSelection: Boolean = false,
) : BaseSmartSearchEngine<SManga>(extraSearchParams) {

    override fun getTitle(result: SManga) = result.originalTitle

    override fun candidateKey(result: SManga): Any = result.url

    override fun rejectAmbiguousResults(): Boolean = strictSelection

    suspend fun regularSearch(
        source: Source,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): Manga? {
        return regularSearch(makeSearchAction(source), title, referenceTitles).let {
            it?.toDomainManga(source.id)
        }
    }

    suspend fun deepSearch(
        source: Source,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): Manga? {
        return deepSearch(makeSearchAction(source), title, referenceTitles).let {
            it?.toDomainManga(source.id)
        }
    }

    private fun makeSearchAction(source: Source): SearchAction<SManga> = { query ->
        migrationRequest(source.id) {
            source.getSearchManga(1, query, source.getFilterList()).mangas
        }
    }
}

internal suspend fun <T> migrationRequest(sourceId: Long, block: suspend () -> T): T =
    SourceRateLimiter.withPermitOrDefer(sourceId, SourceRequestPriority.USER_ACTION) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val causes = generateSequence<Throwable>(e) { cause ->
                cause.cause?.takeUnless { it === cause }
            }.take(8).toList()
            if (causes.none { it is HostCooldownException }) {
                val code = causes.firstNotNullOfOrNull { cause ->
                    Regex("""\b(?:401|403|429|502|503|504)\b""")
                        .find(cause.message.orEmpty())?.value?.toIntOrNull()
                }
                if (code != null) SourceRateLimiter.onResponseCode(sourceId, code)
            }
            throw e
        }
    }
