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
import androidx.compose.runtime.setValue
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.components.AppBar
import kotlinx.coroutines.launch
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun PreferenceScaffold(
    titleRes: StringResource,
    actions: @Composable RowScope.() -> Unit = {},
    onBackPressed: (() -> Unit)? = null,
    groupedCards: Boolean = true,
    itemsProvider: @Composable () -> List<Preference>,
) {
    val items = itemsProvider()
    val state = rememberLazyListState()
    Scaffold(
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
                if (preference.title.isNotBlank() && preference.preferenceItems.any { it.enabled }) {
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
