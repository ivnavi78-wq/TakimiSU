package eu.kanade.presentation.more.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEachIndexed
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import eu.kanade.presentation.more.settings.screen.SettingsSearchTarget
import eu.kanade.presentation.more.settings.widget.SettingsSectionTitle
import eu.kanade.presentation.more.settings.widget.highlightBackground
import kotlinx.coroutines.delay
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.time.Duration.Companion.seconds

/**
 * Preference Screen composable which contains a list of [Preference] items
 * @param items [Preference] items which should be displayed on the preference screen. An item can be a single [PreferenceItem] or a group ([Preference.PreferenceGroup])
 * @param modifier [Modifier] to be applied to the preferenceScreen layout
 */
@Composable
internal fun PreferenceScreen(
    items: List<Preference>,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(0.dp),
    state: LazyListState = rememberLazyListState(),
    searchTarget: SettingsSearchTarget?,
    onToggleGroup: (String) -> Unit = {},
) {
    // KMK -->
    var highlight by remember(searchTarget) { mutableStateOf(searchTarget) }
    LaunchedEffect(searchTarget) {
        val target = searchTarget ?: return@LaunchedEffect
        if (SearchableSettings.pendingSearchTarget === target) SearchableSettings.pendingSearchTarget = null
        val index = items.findHighlightedIndex(target)
        if (index >= 0) {
            state.scrollToItem(index)
            delay(3.seconds)
        }
        highlight = null
    }
    // KMK <--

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

                    val groupHighlight = highlight?.takeIf { !it.isHeader && it.group == preference.title }?.title
                    item {
                        Column(modifier = Modifier.highlightBackground(highlight?.let { it.isHeader && it.title == preference.title } == true)) {
                            // KMK -->
                            if (preference.collapsible) {
                                val toggle = stringResource(
                                    if (preference.preferenceItems.isEmpty()) KMR.strings.takimi_settings_expand else KMR.strings.takimi_settings_collapse,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)
                                        .clip(MaterialTheme.shapes.medium)
                                        .semantics { heading() }
                                        .clickable(role = Role.Button, onClickLabel = toggle) { onToggleGroup(preference.title) }
                                        .heightIn(min = 48.dp)
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(preference.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                    Icon(
                                        if (preference.preferenceItems.isEmpty()) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                                        contentDescription = null,
                                    )
                                }
                            } else {
                                SettingsSectionTitle(preference.title)
                            }
                            // KMK <--
                        }
                    }
                    items(preference.preferenceItems) { item ->
                        PreferenceItem(item = item, highlightKey = groupHighlight)
                    }
                    item {
                        if (i < items.lastIndex) {
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }

                // Create Preference Item
                is Preference.PreferenceItem<*, *> -> item {
                    PreferenceItem(item = preference, highlightKey = highlight?.takeIf { !it.isHeader && it.group == null }?.title)
                }
            }
        }
    }
}

// KMK -->
internal fun List<Preference>.findHighlightedIndex(target: SettingsSearchTarget): Int {
    var index = 0
    for (preference in this) {
        when (preference) {
            is Preference.PreferenceGroup -> {
                if (!preference.enabled) continue
                if (target.isHeader && preference.title == target.title) return index
                if (!target.isHeader && target.group == preference.title) {
                    val row = preference.preferenceItems.indexOfFirst { it.enabled && it.title == target.title }
                    if (row >= 0) return index + 1 + row
                }
                index += preference.preferenceItems.size + 2
            }
            is Preference.PreferenceItem<*, *> -> {
                if (!target.isHeader && target.group == null && preference.enabled && preference.title == target.title) return index
                index++
            }
        }
    }
    return -1
}
// KMK <--
