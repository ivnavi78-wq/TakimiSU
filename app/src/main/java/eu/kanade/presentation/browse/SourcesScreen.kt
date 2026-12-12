package eu.kanade.presentation.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.DataSaverOff
import androidx.compose.material.icons.outlined.DataSaverOn
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.times
import eu.kanade.domain.source.model.installedExtension
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.components.AnimatedFloatingSearchBox
import eu.kanade.presentation.components.SOURCE_SEARCH_BOX_HEIGHT
import eu.kanade.presentation.util.animateItemFastScroll
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreenModel
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreenModel.Listing
import eu.kanade.tachiyomi.util.system.LocaleHelper
import exh.source.EH_SOURCE_ID
import exh.source.EXH_SOURCE_ID
import kotlinx.collections.immutable.ImmutableList
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.isLocal

@Composable
fun SourcesScreen(
    state: SourcesScreenModel.State,
    contentPadding: PaddingValues,
    onGlobalSearch: () -> Unit,
    onClickItem: (Source, Listing) -> Unit,
    onClickPin: (Source) -> Unit,
    onLongClickItem: (Source) -> Unit,
    // KMK -->
    modifier: Modifier = Modifier,
    onChangeSearchQuery: (String?) -> Unit,
    // KMK <--
) {
    // KMK -->
    val lazyListState = rememberLazyListState()

    BackHandler(enabled = !state.searchQuery.isNullOrBlank()) {
        onChangeSearchQuery("")
    }
    // KMK <--

    Column(modifier = modifier.fillMaxSize().padding(contentPadding)) {
        androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxWidth().weight(1f)) {
            when {
                state.isLoading -> LoadingScreen(Modifier.fillMaxSize())
                // KMK -->
                state.searchQuery == null &&
                    // KMK <--
                    state.isEmpty -> EmptyScreen(
                    MR.strings.source_empty_screen,
                    modifier = Modifier.fillMaxSize(),
                )
                // KMK -->
                else -> BoxWithConstraints(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    val density = LocalDensity.current
                    val stackActions = maxWidth.value < 340f * density.fontScale
                    var searchBoxHeight by remember { mutableStateOf(SOURCE_SEARCH_BOX_HEIGHT) }

                    // KMK -->
                    var collapsed by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
                    // KMK <--
                    FastScrollLazyColumn(
                        state = lazyListState,
                        contentPadding = PaddingValues(top = searchBoxHeight),
                        // KMK <--
                    ) {
                        var groupHidden = false
                        state.items.forEach { model ->
                            when (model) {
                                is SourceUiModel.Header -> {
                                    val key = "${model.isCategory}:${model.language}"
                                    val folded = key in collapsed && state.searchQuery.isNullOrBlank()
                                    groupHidden = folded
                                    stickyHeader(
                                        key = "$STICKY_HEADER_KEY_PREFIX-header-${model.hashCode()}",
                                        contentType = "header",
                                    ) {
                                        SourceHeader(
                                            modifier = Modifier
                                                .animateItemFastScroll()
                                                .background(MaterialTheme.colorScheme.background)
                                                .fillMaxWidth(),
                                            folded = folded,
                                            onToggle = {
                                                // KMK -->
                                                collapsed = if (key in collapsed) collapsed - key else collapsed + key
                                                // KMK <--
                                            }.takeIf { state.searchQuery.isNullOrBlank() },
                                            language = model.language,
                                            // SY -->
                                            isCategory = model.isCategory,
                                            // SY <--
                                        )
                                    }
                                }
                                is SourceUiModel.Item -> if (!groupHidden) {
                                    item(
                                        key = "source-${model.source.key()}",
                                        contentType = "item",
                                    ) {
                                        SourceItem(
                                            modifier = Modifier.animateItemFastScroll().fillMaxWidth(),
                                            source = model.source,
                                            // SY -->
                                            showLatest = state.showLatest,
                                            showPin = state.showPin,
                                            stackActions = stackActions,
                                            // SY <--
                                            onClickItem = onClickItem,
                                            onLongClickItem = onLongClickItem,
                                            onClickPin = onClickPin,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // KMK -->
                    AnimatedFloatingSearchBox(
                        listState = lazyListState,
                        searchQuery = state.searchQuery,
                        onChangeSearchQuery = onChangeSearchQuery,
                        placeholderText = stringResource(KMR.strings.action_search_for_source),
                        modifier = Modifier
                            .background(MaterialTheme.colorScheme.background)
                            .padding(
                                horizontal = MaterialTheme.padding.medium,
                                vertical = MaterialTheme.padding.small,
                            )
                            .align(Alignment.TopCenter),
                        onGloballyPositioned = { layoutCoordinates ->
                            searchBoxHeight = with(density) { layoutCoordinates.size.height.toDp() + 2 * MaterialTheme.padding.small }
                        },
                    )
                    // KMK <--
                }
            }
        }
        Button(
            onClick = onGlobalSearch,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Icon(Icons.Outlined.Search, contentDescription = null)
            Text(stringResource(KMR.strings.search_all_sources), modifier = Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun SourceHeader(
    folded: Boolean,
    onToggle: (() -> Unit)?,
    language: String,
    // SY -->
    isCategory: Boolean,
    // SY <--
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Row(
        modifier = modifier.clickable(enabled = onToggle != null) { onToggle?.invoke() }
            .heightIn(min = 48.dp).padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (isCategory) language else LocaleHelper.getSourceDisplayName(language, context),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.header,
        )
        if (onToggle != null) {
            Icon(if (folded) Icons.Outlined.KeyboardArrowDown else Icons.Outlined.KeyboardArrowUp, contentDescription = null)
        }
    }
}

@Composable
private fun SourceItem(
    source: Source,
    // SY -->
    showLatest: Boolean,
    showPin: Boolean,
    stackActions: Boolean,
    // SY <--
    onClickItem: (Source, Listing) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onClickPin: (Source) -> Unit,
    modifier: Modifier = Modifier,
) {
    val hasLatest = source.supportsLatest && showLatest
    val actions: @Composable () -> Unit = {
        if (hasLatest) {
            FilledTonalButton(onClick = { onClickItem(source, Listing.Latest) }) {
                Text(stringResource(MR.strings.latest))
            }
        }
        if (showPin) {
            SourcePinButton(
                isPinned = Pin.Pinned in source.pin,
                onClick = { onClickPin(source) },
            )
        }
        IconButton(onClick = { onLongClickItem(source) }) {
            Icon(Icons.Outlined.MoreVert, contentDescription = stringResource(MR.strings.action_menu))
        }
    }
    if (stackActions || (hasLatest && showPin)) {
        Column(modifier = modifier.fillMaxWidth()) {
            BaseSourceItem(
                source = source,
                onClickItem = { onClickItem(source, Listing.Popular) },
                onLongClickItem = { onLongClickItem(source) },
            )
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) { actions() }
        }
    } else {
        BaseSourceItem(
            modifier = modifier,
            source = source,
            onClickItem = { onClickItem(source, Listing.Popular) },
            onLongClickItem = { onLongClickItem(source) },
            action = { actions() },
        )
    }
}

@Composable
private fun SourcePinButton(
    isPinned: Boolean,
    onClick: () -> Unit,
) {
    val icon = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin
    val tint = if (isPinned) {
        MaterialTheme.colorScheme.primary
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val description = if (isPinned) MR.strings.action_unpin else MR.strings.action_pin
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            tint = tint,
            contentDescription = stringResource(description),
        )
    }
}

@Composable
fun SourceOptionsDialog(
    source: Source,
    onClickPin: () -> Unit,
    onClickDisable: () -> Unit,
    // SY -->
    onClickSetCategories: (() -> Unit)?,
    onClickToggleDataSaver: (() -> Unit)?,
    // SY <--
    onDismiss: () -> Unit,
    // KMK -->
    onClickSettings: (() -> Unit)? = null,
    // KMK <--
) {
    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column(
                modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    color = Color.Transparent,
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column {
                        val textId = if (Pin.Pinned in source.pin) MR.strings.action_unpin else MR.strings.action_pin
                        // KMK -->
                        SourceOptionRow(
                            title = stringResource(textId),
                            onClick = onClickPin,
                            icon = if (Pin.Pinned in source.pin) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        )
                        if (onClickSetCategories != null) {
                            SourceOptionRow(stringResource(MR.strings.categories), onClickSetCategories, Icons.AutoMirrored.Outlined.Label)
                        }
                        if (onClickToggleDataSaver != null) {
                            SourceOptionRow(
                                title = if (source.isExcludedFromDataSaver) {
                                    stringResource(SYMR.strings.data_saver_stop_exclude)
                                } else {
                                    stringResource(SYMR.strings.data_saver_exclude)
                                },
                                onClick = onClickToggleDataSaver,
                                icon = if (source.isExcludedFromDataSaver) Icons.Outlined.DataSaverOff else Icons.Outlined.DataSaverOn,
                            )
                        }
                        if (onClickSettings != null &&
                            source.installedExtension !== null &&
                            source.id !in listOf(LocalSource.ID, EH_SOURCE_ID, EXH_SOURCE_ID)
                        ) {
                            SourceOptionRow(stringResource(MR.strings.label_extension_info), onClickSettings, Icons.Outlined.Info)
                        }
                    }
                }
                if (!source.isLocal()) {
                    SourceOptionRow(stringResource(KMR.strings.hide_source), onClickDisable, Icons.Outlined.VisibilityOff)
                }
                // KMK <--
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(MR.strings.action_cancel)) }
        },
    )
}

@Composable
private fun SourceOptionRow(title: String, onClick: () -> Unit, icon: ImageVector, destructive: Boolean = false) {
    // KMK -->
    val foreground = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(icon, contentDescription = null, tint = foreground)
        Text(text = title, color = foreground, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
    }
    // KMK <--
}

sealed interface SourceUiModel {
    data class Item(val source: Source) : SourceUiModel
    data class Header(val language: String, val isCategory: Boolean) : SourceUiModel
}

// SY -->
@Composable
fun SourceCategoriesDialog(
    source: Source,
    categories: ImmutableList<String>,
    onClickCategories: (List<String>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    // KMK -->
    var newCategories by rememberSaveable(source.id) {
        mutableStateOf(source.categories.toList())
    }
    AlertDialog(
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(text = stringResource(MR.strings.categories))
                Text(text = source.visualName, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (categories.isEmpty()) {
                    Text(stringResource(MR.strings.information_empty_category_dialog))
                } else {
                    Text(
                        text = stringResource(KMR.strings.takimi_source_categories_selected, categories.count { it in newCategories }, categories.size),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Column(
                        modifier = Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        categories.forEach { category ->
                            val checked = category in newCategories
                            Row(
                                modifier = Modifier.fillMaxWidth()
                                    .clip(MaterialTheme.shapes.small)
                                    .background(if (checked) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent)
                                    .toggleable(value = checked, role = Role.Checkbox) { selected ->
                                        newCategories = if (selected) newCategories + category else newCategories - category
                                    }
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    category,
                                    modifier = Modifier.weight(1f),
                                    color = if (checked) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                                )
                                Checkbox(checked = checked, onCheckedChange = null)
                            }
                        }
                    }
                }
            }
        },
        onDismissRequest = onDismissRequest,
        dismissButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_cancel)) }
        },
        confirmButton = {
            TextButton(onClick = { onClickCategories(newCategories) }) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
    // KMK <--
}
// SY <--
