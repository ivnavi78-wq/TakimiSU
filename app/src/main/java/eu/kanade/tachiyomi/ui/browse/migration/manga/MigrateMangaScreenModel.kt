package eu.kanade.tachiyomi.ui.browse.migration.manga

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.source.Source
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class MigrateMangaScreenModel(
    private val sourceId: Long,
    private val sourceManager: SourceManager = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
) : StateScreenModel<MigrateMangaScreenModel.State>(State()) {

    private val _events: Channel<MigrationMangaEvent> = Channel()
    val events: Flow<MigrationMangaEvent> = _events.receiveAsFlow()

    init {
        screenModelScope.launch {
            mutableState.update { state ->
                state.copy(source = sourceManager.getOrStub(sourceId))
            }

            getFavorites.subscribe(sourceId)
                .catch {
                    logcat(LogPriority.ERROR, it)
                    _events.send(MigrationMangaEvent.FailedFetchingFavorites)
                    mutableState.update { state ->
                        state.copy(
                            titleList = persistentListOf(),
                            // KMK -->
                            selection = emptySet(),
                            selectionMode = false,
                            // KMK <--
                        )
                    }
                }
                .map { manga ->
                    manga
                        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
                        .toImmutableList()
                }
                .collectLatest { list ->
                    // KMK -->
                    mutableState.update { state ->
                        val titleIds = list.map { it.id }.toSet()
                        val selection = state.selection.intersect(titleIds)
                        state.copy(
                            titleList = list,
                            selection = selection,
                            selectionMode = state.selectionMode && list.isNotEmpty(),
                        )
                    }
                    // KMK <--
                }
        }
    }

    // KMK -->
    fun enterSelection() = mutableState.update { it.copy(selectionMode = it.titles.isNotEmpty()) }

    fun toggleSelection(item: Manga, fromLongPress: Boolean = false) {
        mutableState.update { state ->
            val index = state.titles.indexOfFirst { it.id == item.id }
            if (index < 0) return@update state
            val selected = state.selection
            val next = when {
                item.id in selected -> selected - item.id
                fromLongPress && selected.isNotEmpty() -> {
                    val first = state.titles.indexOfFirst { it.id in selected }
                    val last = state.titles.indexOfLast { it.id in selected }
                    val anchor = index.coerceIn(first, last)
                    selected + (minOf(index, anchor)..maxOf(index, anchor)).map { state.titles[it].id }
                }
                else -> selected + item.id
            }
            state.copy(selection = next, selectionMode = true)
        }
    }

    fun selectAll() = mutableState.update { state ->
        state.copy(selection = state.titles.mapTo(mutableSetOf()) { it.id }, selectionMode = state.titles.isNotEmpty())
    }

    fun invertSelection() = mutableState.update { state ->
        state.copy(selection = state.titles.mapTo(mutableSetOf()) { it.id } - state.selection)
    }

    fun clearSelection() = mutableState.update { it.copy(selectionMode = false, selection = emptySet()) }
    // KMK <--

    @Immutable
    data class State(
        val source: Source? = null,
        val selectionMode: Boolean = false,
        val selection: Set<Long> = emptySet(),
        private val titleList: ImmutableList<Manga>? = null,
    ) {

        val titles: ImmutableList<Manga>
            get() = titleList ?: persistentListOf()

        val isLoading: Boolean
            get() = source == null || titleList == null

        val isEmpty: Boolean
            get() = titles.isEmpty()

    }
}

sealed interface MigrationMangaEvent {
    data object FailedFetchingFavorites : MigrationMangaEvent
}
