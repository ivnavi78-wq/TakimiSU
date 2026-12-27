package exh.ui.smartsearch

import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreen
import eu.kanade.tachiyomi.ui.manga.RadarIdentityPolicy
import kotlinx.coroutines.CancellationException
import mihon.feature.migration.list.search.SmartSourceSearchEngine
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.workTitles
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SmartSearchScreenModel(
    sourceId: Long,
    private val config: SourcesScreen.SmartSearchConfig,
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
    sourceManager: SourceManager = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
) : StateScreenModel<SmartSearchScreenModel.SearchResults?>(null) {
    // KMK --> A merge search has an owner. Standalone recommendations only have a heading.
    private val smartSearchEngine = SmartSourceSearchEngine(null, strictSelection = config.origMangaId != null)
    // KMK <--

    val source = sourceManager.getOrStub(sourceId)

    init {
        screenModelScope.launchIO {
            val result = try {
                // KMK --> Keep alternative titles when opening search from a card or a library selection.
                val ownerId = config.origMangaId
                val original = ownerId?.let { getManga.awaitStrict(it) }
                val resultManga = when {
                    ownerId == null -> smartSearchEngine.deepSearch(source, config.origTitle)
                    original == null || original.title != config.origTitle -> null
                    else -> {
                        val names = original.workTitles()
                        smartSearchEngine.findReplacement(source, original, names, deep = true)?.takeIf {
                            RadarIdentityPolicy.accepts(names, it.workTitles(), original.author, it.author, original.artist, it.artist) &&
                                getManga.awaitStrict(original.id)?.let { live ->
                                    live.source == original.source && live.url == original.url && live.workTitles() == names
                                } == true
                        }
                    }
                }
                if (resultManga != null && sourceManager.get(sourceId) === source) {
                    val localManga = networkToLocalManga(resultManga, updateInfo = false)
                    // KMK <--
                    SearchResults.Found(localManga)
                } else {
                    SearchResults.NotFound
                }
            } catch (e: Exception) {
                if (e is CancellationException) {
                    throw e
                } else {
                    SearchResults.Error
                }
            }

            mutableState.value = result
        }
    }

    sealed class SearchResults {
        data class Found(val manga: Manga) : SearchResults()
        data object NotFound : SearchResults()
        data object Error : SearchResults()
    }
}
