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
                    val rows = errors.map { error ->
                        LibraryUpdateErrorItem(error, names.getValue(error.mangaSource), selected = false)
                    }
                    mutableState.update { current ->
                        current.withRows(rows.ordered(current.bySource), errorMessages)
                    }
                }
        }
    }

    fun toggleSelection(
        item: LibraryUpdateErrorItem,
        selected: Boolean,
        fromLongPress: Boolean = false,
    ) {
        mutableState.update { state -> state.withSelection(item.error.snapshot(), selected, fromLongPress) }
    }

    fun toggleAllSelection(selected: Boolean) {
        mutableState.update { state -> state.copy(items = state.items.map { it.copy(selected = selected) }) }
    }

    fun invertSelection() {
        mutableState.update { state -> state.copy(items = state.items.map { it.copy(selected = !it.selected) }) }
    }

    fun deleteReviewed(reviewed: List<LibraryUpdateError>) {
        if (reviewed.isEmpty()) return
        screenModelScope.launchIO {
            val removed = deleteLibraryUpdateErrors.deleteUnchanged(reviewed)
            removed.forEach { SourceRadar.clearBrokenError(it) }
            if (removed.size != reviewed.size) mutableState.update { it.copy(incompleteRemoval = true) }
        }
    }

    fun acknowledgeRemoval() {
        mutableState.update { it.copy(incompleteRemoval = false) }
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
    // KMK -->
    val incompleteRemoval: Boolean = false,
    // KMK <--
) {

    val selected = items.filter { it.selected }
    val selectionMode = selected.isNotEmpty()

    // KMK -->
    // Upsert retains the row ID. Even two identical failures have different lastUpdate values.
    internal fun withRows(
        rows: List<LibraryUpdateErrorItem>,
        labels: List<LibraryUpdateErrorMessage>,
    ): LibraryUpdateErrorScreenState {
        val reviewed = selected.associate { it.error.errorId to it.error.snapshot() }
        val updated = rows.map { row ->
            val expected = reviewed[row.error.errorId]
            val keep = expected != null && expected == row.error.snapshot()
            if (row.selected == keep) row else row.copy(selected = keep)
        }
        return copy(isLoading = false, items = updated, messages = labels)
    }

    internal fun withSelection(expected: LibraryUpdateError, select: Boolean, fromLongPress: Boolean): LibraryUpdateErrorScreenState {
        val index = items.indexOfFirst { it.error.errorId == expected.id && it.error.snapshot() == expected }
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

    // KMK -->
    fun getUiModel(collapsed: Set<Long>, unknownError: String, notFoundHint: String): List<LibraryUpdateErrorUiModel> = buildList {
        // KMK <--
        val labels = messages.associate { it.id to it.message }
        // KMK --> Classify once per distinct message, including mixed groups in the default source view.
        val kinds = mutableMapOf<Long, RadarErrorPolicy.Kind>()
        fun kind(item: LibraryUpdateErrorItem) = kinds.getOrPut(item.error.messageId) {
            RadarErrorPolicy.classify(labels[item.error.messageId].orEmpty())
        }
        fun message(item: LibraryUpdateErrorItem) = if (kind(item) == RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT) {
            notFoundHint
        } else {
            labels[item.error.messageId] ?: unknownError
        }
        // KMK <--
        val groups = items.groupBy { if (bySource) it.error.mangaSource else it.error.messageId }
        groups.forEach { (id, entries) ->
            // KMK -->
            val title = if (bySource) entries.first().sourceName else message(entries.first())
            // KMK <--
            val expanded = selectionMode || id !in collapsed
            // KMK -->
            val actionable = if (expanded && !selectionMode) entries else emptyList()
            val repair = actionable.filter { RepairScope.DEFAULT.accepts(RadarErrorPolicy.repairCategory(kind(it))) }
            val login = actionable.filter { kind(it) == RadarErrorPolicy.Kind.AUTH_REQUIRED }
            val header = LibraryUpdateErrorUiModel.Header(id, title, entries, expanded, repair, login)
            add(header)
            if (actionable.isNotEmpty()) add(LibraryUpdateErrorUiModel.Actions(header))
            // KMK <--
            if (expanded) {
                entries.forEach { item ->
                    // KMK -->
                    val detail = if (bySource) message(item) else item.sourceName
                    // KMK <--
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
