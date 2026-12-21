package eu.kanade.tachiyomi.ui.libraryUpdateError

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.util.system.toast
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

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
        var removal by remember { mutableStateOf<List<LibraryUpdateError>?>(null) }
        val context = LocalContext.current
        LaunchedEffect(state.incompleteRemoval) {
            if (state.incompleteRemoval) {
                context.toast(KMR.strings.error_log_remove_incomplete)
                screenModel.acknowledgeRemoval()
            }
        }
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
            // KMK --> Freeze exactly what the user reviewed, before the confirmation opens.
            onDelete = { rows -> removal = rows.map { it.error.snapshot() } },
            // KMK <--
            onErrorSelected = screenModel::toggleSelection,
            // KMK -->
            onSmartRepairClicked = { items -> repair = state.copy(items = items) },
            // KMK <--
            navigateUp = navigator::pop,
        )

        // KMK -->
        removal?.let { reviewed ->
            AlertDialog(
                onDismissRequest = { removal = null },
                title = { Text(stringResource(KMR.strings.error_log_remove_title)) },
                text = { Text(stringResource(KMR.strings.error_log_remove_details, reviewed.size)) },
                confirmButton = {
                    TextButton(
                        onClick = {
                            if (removal === reviewed) screenModel.deleteReviewed(reviewed)
                            removal = null
                        },
                    ) { Text(stringResource(KMR.strings.error_log_remove_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = { removal = null }) { Text(stringResource(MR.strings.action_cancel)) }
                },
            )
        }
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
