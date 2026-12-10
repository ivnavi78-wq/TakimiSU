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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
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
        color = Color.Transparent,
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AppThemePicker(
    currentTheme: AppTheme,
    amoled: Boolean,
    onDismissRequest: () -> Unit,
    onItemClick: (AppTheme) -> Unit,
) {
    val themes = remember { AppTheme.entries.filter { it.titleRes != null } }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = themes.indexOf(currentTheme).coerceAtLeast(0))
    ModalBottomSheet(onDismissRequest = onDismissRequest, containerColor = MaterialTheme.colorScheme.surface) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(MR.strings.pref_app_theme), style = MaterialTheme.typography.titleLarge)
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                    .clip(MaterialTheme.shapes.large)
                    .selectableGroup(),
            ) {
                items(themes, key = { it.name }) { theme ->
                    val selected = theme == currentTheme
                    Row(
                        Modifier.fillMaxWidth()
                            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier)
                            .selectable(selected = selected, role = Role.RadioButton, onClick = { onItemClick(theme) })
                            .heightIn(min = 56.dp).padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ThemePalette(theme, amoled)
                        Text(
                            stringResource(theme.titleRes!!),
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
                        )
                        if (selected) Icon(Icons.Outlined.Check, null, tint = MaterialTheme.colorScheme.onSecondaryContainer)
                    }
                    if (theme != themes.last()) HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                }
            }
        }
    }
}

@Composable
private fun ThemePalette(theme: AppTheme, amoled: Boolean) {
    TachiyomiTheme(appTheme = theme, amoled = amoled) {
        val colors = MaterialTheme.colorScheme
        Row(modifier = Modifier.size(width = 52.dp, height = 22.dp).clip(MaterialTheme.shapes.small)) {
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.background))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.primary))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.secondary))
            Box(modifier = Modifier.weight(1f).fillMaxHeight().background(colors.tertiary))
        }
    }
}
// KMK <--
