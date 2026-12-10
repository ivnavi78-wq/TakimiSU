package eu.kanade.tachiyomi.ui.browse.migration.manga

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.browse.components.SourceIcon
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen

// KMK -->
data class MigrateMangaScreen(private val sourceId: Long) : Screen() {
    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { MigrateMangaScreenModel(sourceId) }
        val state by model.state.collectAsState()
        LaunchedEffect(model) {
            model.events.collectLatest { event ->
                if (event == MigrationMangaEvent.FailedFetchingFavorites) context.toast(MR.strings.internal_error)
            }
        }
        val source = state.source
        if (source == null || state.isLoading) {
            LoadingScreen()
            return
        }
        val header = remember(source) {
            Source(source.id, source.lang, source.name, supportsLatest = false, isStub = source is StubSource)
        }
        val selecting = state.selectionMode
        val list = rememberLazyListState()
        val scope = rememberCoroutineScope()
        BackHandler(enabled = selecting, onBack = model::clearSelection)
        Scaffold(
            topBar = { scroll ->
                AppBar(
                    titleContent = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            SourceIcon(header)
                            AppBarTitle(
                                title = source.name.ifBlank { source.id.toString() },
                                subtitle = if (selecting) {
                                    stringResource(KMR.strings.migrate_titles_selected, state.selection.size, state.titles.size)
                                } else {
                                    stringResource(KMR.strings.migrate_titles_count, state.titles.size)
                                },
                            )
                        }
                    },
                    navigateUp = { if (selecting) model.clearSelection() else navigator.pop() },
                    actions = {
                        if (!state.isEmpty) {
                            val actions = persistentListOf(
                                AppBar.OverflowAction(stringResource(MR.strings.action_select_all), model::selectAll),
                                AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_top)) {
                                    scope.launch { list.scrollToItem(0) }
                                },
                                AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_bottom)) {
                                    scope.launch { list.scrollToItem(state.titles.lastIndex.coerceAtLeast(0)) }
                                },
                            )
                            AppBarActions(
                                if (selecting) {
                                    actions.add(1, AppBar.OverflowAction(stringResource(MR.strings.action_select_inverse), model::invertSelection))
                                } else {
                                    actions
                                },
                            )
                        }
                    },
                    scrollBehavior = scroll,
                )
            },
            bottomBar = {
                val modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp)
                if (selecting) {
                    Button(
                        modifier = modifier,
                        enabled = state.selection.isNotEmpty(),
                        onClick = { if (state.selection.isNotEmpty()) navigator.push(MigrationConfigScreen(state.selection)) },
                    ) { Text(stringResource(KMR.strings.migrate_config_count, state.selection.size)) }
                } else if (!state.isEmpty) {
                    FilledTonalButton(onClick = model::enterSelection, modifier = modifier) {
                        Text(stringResource(KMR.strings.migrate_select_multiple))
                    }
                }
            },
        ) { padding ->
            if (state.isEmpty) {
                EmptyScreen(stringRes = MR.strings.empty_screen, modifier = Modifier.padding(padding))
            } else {
                FastScrollLazyColumn(state = list, contentPadding = padding) {
                    items(state.titles, key = { it.id }) { manga ->
                        val checked = manga.id in state.selection
                        val colors = MaterialTheme.colorScheme
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
                                .fillMaxWidth().clip(MaterialTheme.shapes.medium)
                                .background(if (checked) colors.secondaryContainer else Color.Transparent)
                                .semantics { if (selecting) toggleableState = ToggleableState(checked) }
                                .combinedClickable(
                                    onClick = {
                                        if (selecting) model.toggleSelection(manga) else navigator.push(MigrationConfigScreen(manga.id))
                                    },
                                    onLongClick = { model.toggleSelection(manga, fromLongPress = true) },
                                ).padding(10.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            MangaCover.Book(
                                data = manga,
                                modifier = Modifier.height(76.dp),
                                onClick = if (selecting) null else ({ navigator.push(MangaScreen(manga.id)) }),
                            )
                            Text(manga.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                            if (selecting) {
                                Checkbox(checked = checked, onCheckedChange = null)
                            } else {
                                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                            }
                        }
                    }
                }
            }
        }
    }
}
// KMK <--
