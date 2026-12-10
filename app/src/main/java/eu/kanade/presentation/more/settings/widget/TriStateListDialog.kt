package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.triStateToggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckBox
import androidx.compose.material.icons.rounded.CheckBoxOutlineBlank
import androidx.compose.material.icons.rounded.DisabledByDefault
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

private enum class State {
    CHECKED,
    INVERSED,
    UNCHECKED,
}

// KMK -->
@Composable
fun <T> TriStateListDialog(
    title: String,
    message: String? = null,
    items: List<T>,
    initialChecked: List<T>,
    initialInversed: List<T>,
    itemKey: (T) -> String,
    itemLabel: @Composable (T) -> String,
    onDismissRequest: () -> Unit,
    onValueChanged: (newIncluded: List<T>, newExcluded: List<T>) -> Unit,
) {
    val checkedKeys = initialChecked.map(itemKey).toSet()
    val inversedKeys = initialInversed.map(itemKey).toSet()
    fun initialState(key: String) = when (key) {
        in checkedKeys -> State.CHECKED
        in inversedKeys -> State.INVERSED
        else -> State.UNCHECKED
    }
    val selectionSaver = remember {
        mapSaver<Map<String, State>>(
            save = { selection -> selection.mapValues { it.value.name } },
            restore = { saved -> saved.mapValues { State.valueOf(it.value as String) } },
        )
    }
    var selected by rememberSaveable(stateSaver = selectionSaver) {
        mutableStateOf(items.associate { item -> itemKey(item).let { it to initialState(it) } })
    }
    fun selectedState(item: T): State = itemKey(item).let { selected[it] ?: initialState(it) }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text(text = title) },
        text = {
            Box {
                val listState = rememberLazyListState()
                LazyColumn(modifier = Modifier.heightIn(max = 400.dp), state = listState) {
                    if (message != null) {
                        item {
                            Text(text = message, modifier = Modifier.padding(bottom = 8.dp))
                        }
                    }
                    items(items = items, key = itemKey) { item ->
                        val state = selectedState(item)
                        val label = itemLabel(item)
                        val toggleState = when (state) {
                            State.UNCHECKED -> ToggleableState.Off
                            State.CHECKED -> ToggleableState.On
                            State.INVERSED -> ToggleableState.Indeterminate
                        }
                        val stateLabel = when (state) {
                            State.UNCHECKED -> stringResource(MR.strings.not_selected)
                            State.CHECKED -> stringResource(MR.strings.include, label)
                            State.INVERSED -> stringResource(MR.strings.exclude, label)
                        }
                        Row(
                            modifier = Modifier
                                .clip(MaterialTheme.shapes.small)
                                .triStateToggleable(state = toggleState, role = Role.Checkbox) {
                                    val next = when (state) {
                                        State.UNCHECKED -> State.CHECKED
                                        State.CHECKED -> State.INVERSED
                                        State.INVERSED -> State.UNCHECKED
                                    }
                                    selected = selected + (itemKey(item) to next)
                                }
                                .semantics { stateDescription = stateLabel }
                                .heightIn(min = 48.dp)
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                modifier = Modifier.padding(end = 20.dp),
                                imageVector = when (state) {
                                    State.UNCHECKED -> Icons.Rounded.CheckBoxOutlineBlank
                                    State.CHECKED -> Icons.Rounded.CheckBox
                                    State.INVERSED -> Icons.Rounded.DisabledByDefault
                                },
                                tint = if (state == State.UNCHECKED) LocalContentColor.current else MaterialTheme.colorScheme.primary,
                                contentDescription = null,
                            )
                            Text(text = label, modifier = Modifier.weight(1f))
                        }
                    }
                }

                if (listState.canScrollBackward) HorizontalDivider(modifier = Modifier.align(Alignment.TopCenter))
                if (listState.canScrollForward) HorizontalDivider(modifier = Modifier.align(Alignment.BottomCenter))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val included = items.filter { selectedState(it) == State.CHECKED }
                    val excluded = items.filter { selectedState(it) == State.INVERSED }
                    onValueChanged(included, excluded)
                },
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
// KMK <--
