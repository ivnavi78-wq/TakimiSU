package eu.kanade.presentation.more.settings

import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.List
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.screen.SearchableSettings
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun PreferenceScaffold(
    titleRes: StringResource,
    actions: @Composable RowScope.() -> Unit = {},
    onBackPressed: (() -> Unit)? = null,
    groupedCards: Boolean = true,
    bottomBar: @Composable () -> Unit = {},
    itemsProvider: @Composable () -> List<Preference>,
) {
    // KMK -->
    val groups = itemsProvider()
    var expanded by rememberSaveable {
        val target = SearchableSettings.highlightKey
        mutableStateOf(
            ArrayList(
                groups.filterIsInstance<Preference.PreferenceGroup>().filter { group ->
                    group.collapsible && target != null &&
                        listOf(group).findHighlightedIndex(target, SearchableSettings.highlightGroup) >= 0
                }.map { it.title },
            ),
        )
    }
    val items = groups.map { group ->
        if (group is Preference.PreferenceGroup && group.collapsible && group.title !in expanded) {
            group.copy(preferenceItems = persistentListOf())
        } else {
            group
        }
    }
    // KMK <--
    val state = rememberLazyListState()
    Scaffold(
        bottomBar = bottomBar,
        topBar = {
            AppBar(
                title = stringResource(titleRes),
                navigateUp = onBackPressed,
                actions = {
                    actions()
                    SettingsSectionNavigation(items, state)
                },
                scrollBehavior = it,
            )
        },
        content = { contentPadding ->
            PreferenceScreen(
                items = items,
                state = state,
                contentPadding = contentPadding,
                groupedCards = groupedCards,
                onToggleGroup = { title ->
                    expanded = ArrayList(if (title in expanded) expanded - title else expanded + title)
                },
            )
        },
    )
}

/** Matches the lazy-list slots in PreferenceScreen, including hidden rows and spacers. */
internal fun List<Preference>.sectionDestinations(): List<Pair<String, Int>> = buildList {
    var index = 0
    for (preference in this@sectionDestinations) {
        when (preference) {
            is Preference.PreferenceGroup -> {
                if (!preference.enabled) continue
                if (preference.title.isNotBlank() && (preference.collapsible || preference.preferenceItems.any { it.enabled })) {
                    add(preference.title to index)
                }
                index += preference.preferenceItems.size + 2
            }
            is Preference.PreferenceItem<*, *> -> index++
        }
    }
}

@Composable
internal fun SettingsSectionNavigation(items: List<Preference>, state: LazyListState) {
    val destinations = items.sectionDestinations()
    if (destinations.size < 3) return
    var expanded by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    androidx.compose.foundation.layout.Box {
        IconButton(onClick = { expanded = true }) {
            Icon(Icons.Outlined.List, contentDescription = "Перейти к разделу")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            destinations.forEach { (title, index) ->
                DropdownMenuItem(
                    text = { Text(title) },
                    onClick = {
                        expanded = false
                        scope.launch { state.scrollToItem(index) }
                    },
                )
            }
        }
    }
}
