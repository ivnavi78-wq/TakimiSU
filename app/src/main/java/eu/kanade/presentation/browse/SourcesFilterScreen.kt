package eu.kanade.presentation.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.tachiyomi.ui.browse.source.SourcesFilterScreenModel
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

// KMK -->
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesFilterScreen(
    navigateUp: () -> Unit,
    state: SourcesFilterScreenModel.State.Success,
    onClickLanguage: (String) -> Unit,
    onClickSource: (Source) -> Unit,
    onClickSources: (Boolean, List<Source>) -> Unit,
) {
    var openLanguage by rememberSaveable { mutableStateOf<String?>(null) }
    val counts = remember(state.items, state.disabledSources) {
        state.items.mapValues { (_, sources) -> sources.count { it.id.toString() !in state.disabledSources } }
    }
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(KMR.strings.languages_and_sources),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        if (state.isEmpty) {
            EmptyScreen(stringRes = MR.strings.source_filter_empty_screen, modifier = Modifier.padding(padding))
        } else {
            LazyColumn(
                modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                state.items.forEach { (language, sources) ->
                    item(key = language) {
                        val name = LocaleHelper.getSourceDisplayName(language, LocalContext.current)
                        val enabled = language in state.enabledLanguages
                        val count = counts.getValue(language)
                        Surface(shape = MaterialTheme.shapes.medium, color = Color.Transparent) {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(end = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier.weight(1f).clickable { openLanguage = language }
                                        .heightIn(min = 64.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(name, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            text = when {
                                                !enabled -> stringResource(MR.strings.disabled)
                                                count == sources.size -> stringResource(SYMR.strings.pref_category_all_sources)
                                                else -> stringResource(KMR.strings.sources_selected_count, count, sources.size)
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, contentDescription = null)
                                }
                                Switch(
                                    checked = enabled,
                                    onCheckedChange = { onClickLanguage(language) },
                                    modifier = Modifier.semantics { contentDescription = name },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
    openLanguage?.let { language ->
        val sources = state.items[language] ?: return@let
        val selected = counts.getValue(language)
        val allState = when (selected) {
            0 -> ToggleableState.Off
            sources.size -> ToggleableState.On
            else -> ToggleableState.Indeterminate
        }
        ModalBottomSheet(
            onDismissRequest = { openLanguage = null },
            containerColor = MaterialTheme.colorScheme.surface,
        ) {
            Text(
                stringResource(KMR.strings.sources_for_language, LocaleHelper.getSourceDisplayName(language, LocalContext.current)),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                style = MaterialTheme.typography.titleLarge,
            )
            Row(
                modifier = Modifier.fillMaxWidth().triStateToggleable(
                    state = allState,
                    role = Role.Checkbox,
                    onClick = { onClickSources(allState != ToggleableState.On, sources) },
                ).heightIn(min = 52.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(stringResource(SYMR.strings.pref_category_all_sources), modifier = Modifier.weight(1f))
                TriStateCheckbox(state = allState, onClick = null)
            }
            LazyColumn {
                items(sources, key = { it.id }) { source ->
                    BaseSourceItem(
                        source = source,
                        showLanguageInContent = false,
                        onClickItem = { onClickSource(source) },
                        action = { Checkbox(checked = source.id.toString() !in state.disabledSources, onCheckedChange = null) },
                    )
                }
            }
        }
    }
}
// KMK <--
