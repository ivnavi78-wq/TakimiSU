package eu.kanade.tachiyomi.ui.libraryUpdateError

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import mihon.feature.migration.config.MigrationConfigScreen

class LibraryUpdateErrorScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = rememberScreenModel { LibraryUpdateErrorScreenModel() }
        // KMK -->
        val state by screenModel.state.collectAsStateWithLifecycle()
        // KMK <--
        // KMK --> Pin the chosen rows and their messages for the lifetime of this preview.
        var repair by remember { mutableStateOf<LibraryUpdateErrorScreenState?>(null) }
        // KMK <--

        LibraryUpdateErrorScreen(
            state = state,
            onGroupingChange = screenModel::setGroupBySource,
            onClick = { item ->
                navigator.push(MigrationConfigScreen(item.error.mangaId))
            },
            onClickCover = { item -> navigator.push(MangaScreen(item.error.mangaId)) },
            onMultiMigrateClicked = {
                navigator.push(MigrationConfigScreen(state.selected.map { it.error.mangaId }))
            },
            onSelectAll = screenModel::toggleAllSelection,
            onInvertSelection = screenModel::invertSelection,
            onErrorsDelete = screenModel::deleteSelected,
            onErrorDelete = screenModel::delete,
            onErrorSelected = screenModel::toggleSelection,
            // KMK -->
            onSmartRepairClicked = { items -> repair = state.copy(items = items) },
            // KMK <--
            navigateUp = navigator::pop,
        )

        // KMK -->
        repair?.let { snapshot ->
            TakimiErrorRepairDialog(
                items = snapshot.items,
                messages = snapshot.messages,
                onDismiss = { repair = null },
            )
        }
        // KMK <--
    }
}
