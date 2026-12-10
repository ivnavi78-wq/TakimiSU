package eu.kanade.presentation.more.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.more.settings.widget.PreferenceGroupHeader
import eu.kanade.presentation.more.settings.widget.highlightBackground
import kotlinx.coroutines.delay
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import kotlin.time.Duration.Companion.seconds

/**
 * Preference Screen composable which contains a list of [Preference] items
 * @param items [Preference] items which should be displayed on the preference screen. An item can be a single [PreferenceItem] or a group ([Preference.PreferenceGroup])
 * @param modifier [Modifier] to be applied to the preferenceScreen layout
 */
@Composable
fun PreferenceScreen(
    items: List<Preference>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    groupedCards: Boolean = true,
    state: LazyListState = rememberLazyListState(),
    onToggleGroup: (String) -> Unit = {},
) {
    // Consume the navigation request once, then keep the highlight local to this screen.
    var highlightKey by remember { mutableStateOf(SearchableSettings.highlightKey) }
    val highlightGroup = remember { SearchableSettings.highlightGroup }
    LaunchedEffect(Unit) {
        val target = highlightKey ?: return@LaunchedEffect
        if (SearchableSettings.highlightKey == target && SearchableSettings.highlightGroup == highlightGroup) {
            SearchableSettings.highlightKey = null
            SearchableSettings.highlightGroup = null
        }
        val i = items.findHighlightedIndex(target, highlightGroup)
        if (i >= 0) {
            delay(0.5.seconds)
            state.animateScrollToItem(i)
            delay(3.seconds)
        }
        highlightKey = null
    }

    ScrollbarLazyColumn(
        modifier = modifier,
        state = state,
        contentPadding = contentPadding,
    ) {
        items.fastForEachIndexed { i, preference ->
            when (preference) {
                // Create Preference Group
                is Preference.PreferenceGroup -> {
                    if (!preference.enabled) return@fastForEachIndexed

                    val groupHighlight = highlightKey.takeIf { highlightGroup == null || highlightGroup == preference.title }
                    item {
                        Column(modifier = Modifier.highlightBackground(groupHighlight == preference.title)) {
                            // KMK -->
                            if (preference.collapsible) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                        .clip(MaterialTheme.shapes.medium)
                                        .background(MaterialTheme.colorScheme.surfaceContainer)
                                        .clickable { onToggleGroup(preference.title) }
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(preference.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                                    Icon(
                                        if (preference.preferenceItems.isEmpty()) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                        contentDescription = null,
                                    )
                                }
                            } else if (groupedCards) {
                                Text(
                                    text = preference.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 10.dp),
                                )
                            } else {
                                PreferenceGroupHeader(title = preference.title)
                            }
                            // KMK <--
                        }
                    }
                    itemsIndexed(preference.preferenceItems) { index, item ->
                        if (groupedCards && item.isConnectedRow()) {
                            val first = preference.preferenceItems.subList(0, index).lastOrNull { it.enabled }
                                ?.isConnectedRow() != true
                            val last = preference.preferenceItems.subList(index + 1, preference.preferenceItems.size)
                                .firstOrNull { it.enabled }?.isConnectedRow() != true
                            GroupedPreferenceRow(
                                item = item,
                                highlightKey = groupHighlight,
                                first = first,
                                last = last,
                            )
                        } else {
                            PreferenceItem(item = item, highlightKey = groupHighlight)
                        }
                    }
                    item {
                        if (i < items.lastIndex) {
                            Spacer(modifier = Modifier.height(if (groupedCards) 8.dp else 12.dp))
                        }
                    }
                }

                // Create Preference Item
                is Preference.PreferenceItem<*, *> -> item {
                    if (groupedCards && preference.isConnectedRow()) {
                        GroupedPreferenceRow(
                            item = preference,
                            highlightKey = highlightKey.takeIf { highlightGroup == null },
                            first = items.subList(0, i).lastOrNull { it.enabled }?.isConnectedRow() != true,
                            last = items.subList(i + 1, items.size).firstOrNull { it.enabled }?.isConnectedRow() != true,
                        )
                    } else {
                        PreferenceItem(item = preference, highlightKey = highlightKey.takeIf { highlightGroup == null })
                    }
                }
            }
        }
    }
}

private fun Preference.isConnectedRow(): Boolean = this is Preference.PreferenceItem<*, *> &&
    this !is Preference.PreferenceItem.InfoPreference && this !is Preference.PreferenceItem.CustomPreference

@Composable
private fun GroupedPreferenceRow(
    item: Preference.PreferenceItem<*, *>,
    highlightKey: String?,
    first: Boolean,
    last: Boolean,
) {
    if (!item.enabled) return
    val shape = RoundedCornerShape(
        topStart = if (first) 20.dp else 5.dp,
        topEnd = if (first) 20.dp else 5.dp,
        bottomStart = if (last) 20.dp else 5.dp,
        bottomEnd = if (last) 20.dp else 5.dp,
    )
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .padding(bottom = if (item.enabled && !last) 2.dp else 0.dp)
            .clip(shape)
            .background(
                if (item.title == highlightKey) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                },
            ),
    ) {
        PreferenceItem(item = item, highlightKey = null)
    }
}

internal fun List<Preference>.findHighlightedIndex(highlightKey: String, highlightGroup: String? = null): Int {
    var index = 0
    var groupIndex = -1
    for (preference in this) {
        when (preference) {
            is Preference.PreferenceGroup -> {
                if (!preference.enabled) continue
                val groupMatches = highlightGroup == null || highlightGroup == preference.title
                if (groupMatches && groupIndex < 0 && preference.title == highlightKey) groupIndex = index
                index++ // Header
                for (item in preference.preferenceItems) {
                    if (groupMatches && item.enabled && item.title == highlightKey) return index
                    index++
                }
                index++ // Spacer item, including the final empty spacer
            }
            is Preference.PreferenceItem<*, *> -> {
                if (highlightGroup == null && preference.enabled && preference.title == highlightKey) return index
                index++
            }
        }
    }
    // Keep existing item navigation if a group and an item have the same title.
    return groupIndex
}
