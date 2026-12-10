package eu.kanade.presentation.more.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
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
) {
    val state = rememberLazyListState()
    // Consume the navigation request once, then keep the highlight local to this screen.
    var highlightKey by remember { mutableStateOf(SearchableSettings.highlightKey) }
    LaunchedEffect(Unit) {
        val target = highlightKey ?: return@LaunchedEffect
        if (SearchableSettings.highlightKey == target) SearchableSettings.highlightKey = null
        val i = items.findHighlightedIndex(target)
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

                    item {
                        Column(modifier = Modifier.highlightBackground(highlightKey == preference.title)) {
                            PreferenceGroupHeader(title = preference.title)
                        }
                    }
                    items(preference.preferenceItems) { item ->
                        PreferenceItem(
                            item = item,
                            highlightKey = highlightKey,
                        )
                    }
                    item {
                        if (i < items.lastIndex) {
                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }

                // Create Preference Item
                is Preference.PreferenceItem<*, *> -> item {
                    PreferenceItem(
                        item = preference,
                        highlightKey = highlightKey,
                    )
                }
            }
        }
    }
}

internal fun List<Preference>.findHighlightedIndex(highlightKey: String): Int {
    var index = 0
    var groupIndex = -1
    for (preference in this) {
        when (preference) {
            is Preference.PreferenceGroup -> {
                if (!preference.enabled) continue
                if (groupIndex < 0 && preference.title == highlightKey) groupIndex = index
                index++ // Header
                for (item in preference.preferenceItems) {
                    if (item.enabled && item.title == highlightKey) return index
                    index++
                }
                index++ // Spacer item, including the final empty spacer
            }
            is Preference.PreferenceItem<*, *> -> {
                if (preference.enabled && preference.title == highlightKey) return index
                index++
            }
        }
    }
    // Keep existing item navigation if a group and an item have the same title.
    return groupIndex
}
