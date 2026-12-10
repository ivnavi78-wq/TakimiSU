package eu.kanade.presentation.reader.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.util.system.hasDisplayCutout
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

private val themes = listOf(
    MR.strings.black_background to 1,
    MR.strings.gray_background to 2,
    MR.strings.white_background to 0,
    MR.strings.automatic_background to 3,
)

private val flashColors = listOf(
    MR.strings.pref_flash_style_black to ReaderPreferences.FlashColor.BLACK,
    MR.strings.pref_flash_style_white to ReaderPreferences.FlashColor.WHITE,
    MR.strings.pref_flash_style_white_black to ReaderPreferences.FlashColor.WHITE_BLACK,
)

@Composable
internal fun GeneralPage(screenModel: ReaderSettingsScreenModel) {
    val readerTheme by screenModel.preferences.readerTheme().collectAsState()

    val fullscreen = screenModel.preferences.fullscreen()
    val isFullscreen by fullscreen.collectAsState()
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column {
                Text(
                    stringResource(MR.strings.pref_reader_theme),
                    Modifier.padding(start = 16.dp, top = 12.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                BackgroundChoices(readerTheme) { screenModel.preferences.readerTheme().set(it) }
                SwitchPreferenceWidget(
                    title = stringResource(MR.strings.pref_fullscreen),
                    checked = isFullscreen,
                    onCheckedChanged = fullscreen::set,
                )
                if (isFullscreen && LocalActivity.current?.hasDisplayCutout() == true) {
                    val cutout = screenModel.preferences.drawUnderCutout()
                    val enabled by cutout.collectAsState()
                    SwitchPreferenceWidget(
                        title = stringResource(MR.strings.pref_cutout_short),
                        checked = enabled,
                        onCheckedChanged = cutout::set,
                    )
                }
                val keepOn = screenModel.preferences.keepScreenOn()
                val enabled by keepOn.collectAsState()
                SwitchPreferenceWidget(
                    title = stringResource(MR.strings.pref_keep_screen_on),
                    checked = enabled,
                    onCheckedChanged = keepOn::set,
                )
            }
        }
        ExpandableReaderSection("Навигация") {
            CheckboxItem(
                label = stringResource(MR.strings.pref_show_page_number),
                pref = screenModel.preferences.showPageNumber(),
            )

            // SY -->
            val forceHorizontalSeekbar by screenModel.preferences.forceHorizontalSeekbar().collectAsState()
            CheckboxItem(
                label = "Горизонтальный ползунок страниц",
                pref = screenModel.preferences.forceHorizontalSeekbar(),
            )

            if (!forceHorizontalSeekbar) {
                CheckboxItem(
                    label = "Вертикальный ползунок в альбомном режиме",
                    pref = screenModel.preferences.landscapeVerticalSeekbar(),
                )

                CheckboxItem(
                    label = "Вертикальный ползунок слева",
                    pref = screenModel.preferences.leftVerticalSeekbar(),
                )
            }
            // SY <--

            CheckboxItem(
                label = stringResource(MR.strings.pref_read_with_long_tap),
                pref = screenModel.preferences.readWithLongTap(),
            )

            CheckboxItem(
                label = stringResource(MR.strings.pref_always_show_chapter_transition),
                pref = screenModel.preferences.alwaysShowChapterTransition(),
            )

            // SY -->
        /*CheckboxItem(
            label = stringResource(MR.strings.pref_page_transitions),
            pref = screenModel.preferences.pageTransitions(),
        ) SY <-- */

            // SY -->
            CheckboxItem(
                label = stringResource(SYMR.strings.auto_webtoon_mode),
                pref = screenModel.preferences.useAutoWebtoon(),
            )
            // SY <--
        }
        ExpandableReaderSection("E-Ink") {
            val flashPageState by screenModel.preferences.flashOnPageChange().collectAsState()

            val flashMillisPref = screenModel.preferences.flashDurationMillis()
            val flashMillis by flashMillisPref.collectAsState()

            val flashIntervalPref = screenModel.preferences.flashPageInterval()
            val flashInterval by flashIntervalPref.collectAsState()

            val flashColorPref = screenModel.preferences.flashColor()
            val flashColor by flashColorPref.collectAsState()

            CheckboxItem(
                label = stringResource(MR.strings.pref_flash_page),
                pref = screenModel.preferences.flashOnPageChange(),
            )

            if (flashPageState) {
                SliderItem(
                    value = flashMillis / ReaderPreferences.MILLI_CONVERSION,
                    valueRange = 1..15,
                    label = stringResource(MR.strings.pref_flash_duration),
                    valueString = stringResource(MR.strings.pref_flash_duration_summary, flashMillis),
                    onChange = { flashMillisPref.set(it * ReaderPreferences.MILLI_CONVERSION) },
                    pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                SliderItem(
                    value = flashInterval,
                    valueRange = 1..10,
                    label = stringResource(MR.strings.pref_flash_page_interval),
                    valueString = pluralStringResource(MR.plurals.pref_pages, flashInterval, flashInterval),
                    onChange = {
                        flashIntervalPref.set(it)
                    },
                    pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                )
                SettingsChipRow(MR.strings.pref_flash_with) {
                    flashColors.forEach { (labelRes, value) ->
                        FilterChip(
                            selected = flashColor == value,
                            onClick = { flashColorPref.set(value) },
                            label = { Text(stringResource(labelRes)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackgroundChoices(selected: Int, onSelect: (Int) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
        val perRow = if (maxWidth >= 270.dp * LocalDensity.current.fontScale) 4 else 2
        Column(Modifier.selectableGroup()) {
            themes.chunked(perRow).forEach { choices ->
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    choices.forEach { (label, value) ->
                        val active = selected == value
                        val shape = MaterialTheme.shapes.small
                        Column(
                            Modifier.weight(1f).clip(shape).selectable(active, role = Role.RadioButton) { onSelect(value) }
                                .heightIn(min = 48.dp).padding(2.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            val color = when (value) {
                                0 -> Color.White
                                1 -> Color.Black
                                else -> Color.Gray
                            }
                            Box(
                                Modifier.fillMaxWidth().height(32.dp).clip(shape)
                                    .background(color)
                                    .then(
                                        if (value == 3) {
                                            Modifier.background(
                                                Brush.linearGradient(0f to Color.White, 0.5f to Color.White, 0.501f to Color.DarkGray, 1f to Color.DarkGray),
                                            )
                                        } else {
                                            Modifier
                                        },
                                    )
                                    .border(if (active) 2.dp else 1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, shape),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (active) {
                                    Icon(
                                        Icons.Outlined.Check,
                                        null,
                                        modifier = Modifier.background(MaterialTheme.colorScheme.primary, shape),
                                        tint = MaterialTheme.colorScheme.onPrimary,
                                    )
                                }
                            }
                            Text(stringResource(if (value == 3) KMR.strings.reader_background_auto_short else label), style = MaterialTheme.typography.labelMedium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExpandableReaderSection(title: String, content: @Composable () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val state = stringResource(if (expanded) KMR.strings.backup_group_expanded else KMR.strings.backup_group_collapsed)
    Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = state }.heightIn(min = 48.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (expanded) content()
        }
    }
}

@Composable
internal fun ReaderControlSection(title: String, subtitle: String, content: @Composable () -> Unit) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.padding(horizontal = 4.dp)) {
            Text(title, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMedium)
            Text(subtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainer,
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) { content() }
        }
    }
}
