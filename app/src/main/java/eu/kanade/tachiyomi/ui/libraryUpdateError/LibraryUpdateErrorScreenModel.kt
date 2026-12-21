package eu.kanade.tachiyomi.ui.libraryUpdateError

import androidx.compose.runtime.Immutable
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.presentation.libraryUpdateError.components.LibraryUpdateErrorUiModel
import eu.kanade.tachiyomi.ui.manga.RadarErrorCategory
import eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateErrorMessage.interactor.GetLibraryUpdateErrorMessages
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class LibraryUpdateErrorScreenModel(
    private val getLibraryUpdateErrorWithRelations: GetLibraryUpdateErrorWithRelations = Injekt.get(),
    private val getLibraryUpdateErrorMessages: GetLibraryUpdateErrorMessages = Injekt.get(),
    private val deleteLibraryUpdateErrors: DeleteLibraryUpdateErrors = Injekt.get(),
    libraryPreferences: LibraryPreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
) : StateScreenModel<LibraryUpdateErrorScreenState>(LibraryUpdateErrorScreenState()) {

    private val groupBySource = libraryPreferences.groupUpdateErrorsBySource()

    fun setGroupBySource(value: Boolean) {
        groupBySource.set(value)
        mutableState.update { it.copy(bySource = value, items = it.items.ordered(value)) }
    }

    private fun List<LibraryUpdateErrorItem>.ordered(bySource: Boolean) = if (bySource) {
        sortedWith(compareBy({ it.sourceName }, { it.error.mangaSource }, { -it.error.lastUpdate }))
    } else {
        sortedWith(compareBy({ it.error.messageId }, { -it.error.lastUpdate }))
    }

    // KMK --> Keep selection only in the current immutable snapshot, including during DB emissions.
    init {
        mutableState.update { it.copy(bySource = groupBySource.get()) }
        screenModelScope.launchIO {
            getLibraryUpdateErrorWithRelations.subscribeAll()
                .collectLatest { errors ->
                    val errorMessages = getLibraryUpdateErrorMessages.await()
                    val names = errors.map { it.mangaSource }.distinct().associateWith { sourceManager.resolveSource(it).name }
                    mutableState.update { current ->
                        val selectedIds = current.selected.mapTo(HashSet()) { it.error.errorId }
                        current.copy(
                            isLoading = false,
                            items = errors.map { error ->
                                LibraryUpdateErrorItem(error, names.getValue(error.mangaSource), error.errorId in selectedIds)
                            }.ordered(current.bySource),
                            messages = errorMessages,
                        )
                    }
                }
        }
    }

    fun toggleSelection(
        item: LibraryUpdateErrorItem,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        mutableState.update { state -> state.withSelection(item.error.errorId, selected, fromLongPress) }
    }

    fun toggleAllSelection(selected: Boolean) {
        mutableState.update { state -> state.copy(items = state.items.map { it.copy(selected = selected) }) }
    }

    fun invertSelection() {
        mutableState.update { state -> state.copy(items = state.items.map { it.copy(selected = !it.selected) }) }
    }

    fun deleteSelected() = deleteItems(state.value.selected)

    fun delete(errorId: Long) = deleteItems(state.value.items.filter { it.error.errorId == errorId })

    private fun deleteItems(items: List<LibraryUpdateErrorItem>) {
        if (items.isEmpty()) return
        screenModelScope.launchIO {
            deleteLibraryUpdateErrors.deleteUnchanged(items.map { it.error.snapshot() }).forEach { SourceRadar.clearBrokenError(it) }
        }
    }
    // KMK <--
}

// KMK -->
internal fun LibraryUpdateErrorWithRelations.snapshot() = LibraryUpdateError(errorId, mangaId, messageId, lastUpdate)

internal enum class RepairScope {
    DEFAULT,
    SAME_SOURCE_ONLY,
    INCLUDE_TEMPORARY,
    ;

    fun accepts(category: RadarErrorCategory): Boolean = when (category) {
        RadarErrorCategory.URL_OR_404 -> true
        RadarErrorCategory.DEAD_OR_MISSING_SOURCE -> this != SAME_SOURCE_ONLY
        RadarErrorCategory.TEMPORARY_OR_AUTH -> this == INCLUDE_TEMPORARY
    }
}
// KMK <--

@Immutable
data class LibraryUpdateErrorScreenState(
    val isLoading: Boolean = true,
    val bySource: Boolean = true,
    val items: List<LibraryUpdateErrorItem> = emptyList(),
    val messages: List<LibraryUpdateErrorMessage> = emptyList(),
) {

    val selected = items.filter { it.selected }
    val selectionMode = selected.isNotEmpty()

    // KMK -->
    internal fun withSelection(errorId: Long, select: Boolean, fromLongPress: Boolean): LibraryUpdateErrorScreenState {
        val index = items.indexOfFirst { it.error.errorId == errorId }
        if (index < 0 || items[index].selected == select) return this
        val range = if (select && fromLongPress && selectionMode) {
            val first = items.indexOfFirst { it.selected }
            val last = items.indexOfLast { it.selected }
            index.coerceAtMost(last)..index.coerceAtLeast(first)
        } else {
            index..index
        }
        val updated = items.toMutableList()
        for (position in range) updated[position] = updated[position].copy(selected = select)
        return copy(items = updated)
    }
    // KMK <--

    fun getUiModel(collapsed: Set<Long>): List<LibraryUpdateErrorUiModel> = buildList {
        val labels = messages.associate { it.id to it.message }
        // KMK --> Classify once per distinct message, including mixed groups in the default source view.
        val kinds = mutableMapOf<Long, RadarErrorPolicy.Kind>()
        fun kind(item: LibraryUpdateErrorItem) = kinds.getOrPut(item.error.messageId) {
            RadarErrorPolicy.classify(labels[item.error.messageId].orEmpty())
        }
        // KMK <--
        val groups = items.groupBy { if (bySource) it.error.mangaSource else it.error.messageId }
        groups.forEach { (id, entries) ->
            val title = if (bySource) entries.first().sourceName else labels[id] ?: "Неизвестная ошибка"
            val expanded = selectionMode || id !in collapsed
            // KMK -->
            val actionable = if (expanded && !selectionMode) entries else emptyList()
            val repair = actionable.filter { RepairScope.DEFAULT.accepts(RadarErrorPolicy.repairCategory(kind(it))) }
            val login = actionable.filter { kind(it) == RadarErrorPolicy.Kind.AUTH_REQUIRED }
            add(LibraryUpdateErrorUiModel.Header(id, title, entries, expanded, repair, login))
            // KMK <--
            if (expanded) {
                entries.forEach { item ->
                    val detail = if (bySource) labels[item.error.messageId] ?: "Неизвестная ошибка" else item.sourceName
                    add(LibraryUpdateErrorUiModel.Item(item, detail))
                }
            }
        }
    }
}

@Immutable
data class LibraryUpdateErrorItem(
    val error: LibraryUpdateErrorWithRelations,
    val sourceName: String,
    val selected: Boolean,
    // KMK --> Selection-only copies keep the already resolved thumbnail from the IO snapshot.
    val mangaCover: MangaCover = MangaCover(
        mangaId = error.mangaId,
        sourceId = error.mangaSource,
        isMangaFavorite = error.favorite,
        ogUrl = error.mangaThumbnail,
        lastModified = error.coverLastModified,
    ),
    // KMK <--
)
