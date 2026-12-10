package eu.kanade.presentation.reader.settings

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.util.system.hasDisplayCutout
import tachiyomi.i18n.MR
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

    val flashPageState by screenModel.preferences.flashOnPageChange().collectAsState()

    val flashMillisPref = screenModel.preferences.flashDurationMillis()
    val flashMillis by flashMillisPref.collectAsState()

    val flashIntervalPref = screenModel.preferences.flashPageInterval()
    val flashInterval by flashIntervalPref.collectAsState()

    val flashColorPref = screenModel.preferences.flashColor()
    val flashColor by flashColorPref.collectAsState()

    ReaderControlSection("Экран и фон", "Фон страницы и использование пространства экрана") {
        SettingsChipRow(MR.strings.pref_reader_theme) {
            themes.forEach { (labelRes, value) ->
                FilterChip(
                    selected = readerTheme == value,
                    onClick = { screenModel.preferences.readerTheme().set(value) },
                    label = { Text(stringResource(labelRes)) },
                )
            }
        }

        CheckboxItem(
            label = stringResource(MR.strings.pref_fullscreen),
            pref = screenModel.preferences.fullscreen(),
        )

        val isFullscreen by screenModel.preferences.fullscreen().collectAsState()
        if (LocalActivity.current?.hasDisplayCutout() == true && isFullscreen) {
            CheckboxItem(
                label = stringResource(MR.strings.pref_cutout_short),
                pref = screenModel.preferences.drawUnderCutout(),
            )
        }

        CheckboxItem(
            label = stringResource(MR.strings.pref_keep_screen_on),
            pref = screenModel.preferences.keepScreenOn(),
        )
    }
    ReaderControlSection("Навигация", "Ползунок, номер страницы и переходы между главами") {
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
    ReaderControlSection("E-Ink", "Вспышка при смене страницы") {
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
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Column(modifier = Modifier.padding(vertical = 4.dp)) { content() }
        }
    }
}
