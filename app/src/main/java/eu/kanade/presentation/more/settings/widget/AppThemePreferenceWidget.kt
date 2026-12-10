package eu.kanade.presentation.more.settings.widget

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.core.app.ActivityCompat
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.TachiyomiTheme
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
@Composable
internal fun AppThemePreferenceWidget(
    value: AppTheme,
    amoled: Boolean,
    onItemClick: (AppTheme) -> Unit,
) {
    val context = LocalContext.current
    var showPicker by rememberSaveable { mutableStateOf(false) }
    val currentTheme = value.takeIf { it.titleRes != null } ?: AppTheme.DEFAULT

    Surface(
        onClick = { showPicker = true },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        BoxWithConstraints {
            val stackPalette = maxWidth.value < 340f * LocalDensity.current.fontScale
            Row(
                modifier = Modifier.heightIn(min = 72.dp).padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(MR.strings.pref_app_theme), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        text = stringResource(currentTheme.titleRes!!),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (stackPalette) {
                        ThemePalette(currentTheme, amoled)
                    }
                }
                if (!stackPalette) {
                    ThemePalette(currentTheme, amoled)
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    if (showPicker) {
        AppThemePicker(
            currentTheme = currentTheme,
            amoled = amoled,
            onDismissRequest = { showPicker = false },
            onItemClick = { theme ->
                showPicker = false
                if (theme != value) {
                    onItemClick(theme)
                    (context as? Activity)?.let { ActivityCompat.recreate(it) }
                }
            },
        )
    }
}

@Composable
private fun AppThemePicker(
    currentTheme: AppTheme,
    amoled: Boolean,
    onDismissRequest: () -> Unit,
    onItemClick: (AppTheme) -> Unit,
) {
    val themes = remember { AppTheme.entries.filter { it.titleRes != null } }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = themes.indexOf(currentTheme).coerceAtLeast(0))
    AlertDialog(
        onDismissRequest = onDismissRequest,
        modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 16.dp),
        properties = DialogProperties(usePlatformDefaultWidth = false),
        title = { Text(stringResource(MR.strings.pref_app_theme)) },
        text = {
            BoxWithConstraints {
                val stackPalette = maxWidth.value < 400f * LocalDensity.current.fontScale
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 440.dp).selectableGroup(),
                    state = state,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    items(themes, key = { it.name }) { theme ->
                        val selected = theme == currentTheme
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.medium)
                                .selectable(selected = selected, role = Role.RadioButton, onClick = { onItemClick(theme) }),
                            shape = MaterialTheme.shapes.medium,
                            color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        ) {
                            Row(
                                modifier = Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(stringResource(theme.titleRes!!), style = MaterialTheme.typography.bodyLarge)
                                    if (stackPalette) ThemePalette(theme, amoled)
                                }
                                if (!stackPalette) ThemePalette(theme, amoled)
                                RadioButton(selected = selected, onClick = null)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) { Text(stringResource(MR.strings.action_close)) }
        },
    )
}

@Composable
private fun ThemePalette(theme: AppTheme, amoled: Boolean) {
    TachiyomiTheme(appTheme = theme, amoled = amoled) {
        val colors = MaterialTheme.colorScheme
        Row(modifier = Modifier.size(width = 64.dp, height = 32.dp).clip(MaterialTheme.shapes.small)) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.background))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.primary))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.secondary))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.tertiary))
        }
    }
}
// KMK <--
