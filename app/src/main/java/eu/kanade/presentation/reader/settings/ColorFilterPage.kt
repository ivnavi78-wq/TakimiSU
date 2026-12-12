package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.graphics.alpha
import androidx.core.graphics.blue
import androidx.core.graphics.green
import androidx.core.graphics.red
import eu.kanade.tachiyomi.ui.reader.ScanGpuPreset
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import eu.kanade.tachiyomi.ui.reader.TakimiSheetSwitchRow
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences.Companion.ColorFilterMode
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
internal fun ColorFilterPage(screenModel: ReaderSettingsScreenModel) {
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val manga by screenModel.mangaFlow.collectAsState()
    val rawMangaId = manga?.id ?: -1L
    val mangaId = eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.resolvePrimaryMangaId(rawMangaId)

    val activePreset by TakimiScanEnhancer.activeGpuPreset.collectAsState()
    val defaultPreset by TakimiScanEnhancer.defaultGpuPreset.collectAsState()
    val manualAdj by TakimiScanEnhancer.manualAdjustments.collectAsState()

    val gapTrimPref = remember { prefStore.getBoolean(TakimiScanEnhancer.GAP_TRIM_PREF_KEY, false) }
    val seamTrimPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SEAM_TRIM_PREF_KEY, false) }
    val smartAmoledPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SMART_AMOLED_BW_PREF_KEY, false) }
    val sharpenPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SHARPEN_PREF_KEY, false) }

    val nightEnabledPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_ENABLED_PREF_KEY, false) }
    val nightStartPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_START_HOUR_PREF_KEY, 23) }
    val nightEndPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_END_HOUR_PREF_KEY, 7) }
    val nightAlphaPref = remember { prefStore.getFloat(TakimiReaderSession.NIGHT_ALPHA_PREF_KEY, 0.25f) }
    val nightWarmPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_WARM_PREF_KEY, true) }

    val gapTrim by gapTrimPref.changes().collectAsState(initial = gapTrimPref.get())
    val seamTrim by seamTrimPref.changes().collectAsState(initial = seamTrimPref.get())
    val smartAmoled by smartAmoledPref.changes().collectAsState(initial = smartAmoledPref.get())
    val sharpen by sharpenPref.changes().collectAsState(initial = sharpenPref.get())

    val nightEnabled by nightEnabledPref.changes().collectAsState(initial = nightEnabledPref.get())
    val nightStart by nightStartPref.changes().collectAsState(initial = nightStartPref.get())
    val nightEnd by nightEndPref.changes().collectAsState(initial = nightEndPref.get())
    val nightAlpha by nightAlphaPref.changes().collectAsState(initial = nightAlphaPref.get())
    val nightWarm by nightWarmPref.changes().collectAsState(initial = nightWarmPref.get())

    var showManualTuning by remember { mutableStateOf(!manualAdj.isIdentity) }
    var hasOverride by remember(mangaId, activePreset, defaultPreset) {
        mutableStateOf(TakimiScanEnhancer.hasExplicitPresetForManga(mangaId))
    }

    ReaderControlSection("Цветовой пресет", "Настройка для тайтла с предпросмотром на открытой странице") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // KMK --> Keep the selected preset visible without covering the page with a grid.
            var choosingPreset by remember(mangaId) { mutableStateOf(false) }
            val inheritPreset = mangaId > 0L && !hasOverride
            val defaultLabel = stringResource(KMR.strings.takimi_reader_inherit_preset, defaultPreset.label)
            Box {
                FilledTonalButton(onClick = { choosingPreset = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (inheritPreset) defaultLabel else activePreset.label, modifier = Modifier.weight(1f))
                    Icon(Icons.Outlined.ArrowDropDown, contentDescription = null)
                }
                DropdownMenu(expanded = choosingPreset, onDismissRequest = { choosingPreset = false }) {
                    if (mangaId > 0L) {
                        DropdownMenuItem(
                            text = { Text(defaultLabel) },
                            trailingIcon = { if (inheritPreset) Icon(Icons.Outlined.Check, contentDescription = null) },
                            onClick = {
                                TakimiScanEnhancer.clearPresetOverrideForManga(mangaId, prefStore)
                                hasOverride = false
                                choosingPreset = false
                            },
                        )
                    }
                    ScanGpuPreset.entries.forEach { preset ->
                        DropdownMenuItem(
                            text = { Text(preset.label) },
                            trailingIcon = {
                                if (!inheritPreset && activePreset == preset) Icon(Icons.Outlined.Check, contentDescription = null)
                            },
                            onClick = {
                                TakimiScanEnhancer.setPresetForManga(mangaId, preset, prefStore)
                                hasOverride = TakimiScanEnhancer.hasExplicitPresetForManga(mangaId)
                                choosingPreset = false
                            },
                        )
                    }
                }
            }
            // KMK <--

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                TextButton(
                    onClick = { showManualTuning = !showManualTuning },
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (showManualTuning) "Скрыть тонкую подстройку" else "Контраст, цвет и теплота")
                }
                if (!manualAdj.isIdentity) {
                    TextButton(onClick = { TakimiScanEnhancer.resetManualAdjustments(prefStore) }) {
                        Text("Сброс")
                    }
                }
            }

            if (showManualTuning) {
                Text(
                    text = "Контраст: %.2fx".format(manualAdj.contrast),
                    style = MaterialTheme.typography.labelSmall,
                )
                Slider(
                    value = manualAdj.contrast,
                    onValueChange = { TakimiScanEnhancer.setManualAdjustments(contrast = it, preferenceStore = prefStore) },
                    valueRange = 0.70f..1.50f,
                )
                Text(
                    text = "Насыщенность: %.2fx".format(manualAdj.saturation),
                    style = MaterialTheme.typography.labelSmall,
                )
                Slider(
                    value = manualAdj.saturation,
                    onValueChange = { TakimiScanEnhancer.setManualAdjustments(saturation = it, preferenceStore = prefStore) },
                    valueRange = 0.0f..1.80f,
                )
                Text(
                    text = "Теплота: %+.0f".format(manualAdj.warmth),
                    style = MaterialTheme.typography.labelSmall,
                )
                Slider(
                    value = manualAdj.warmth,
                    onValueChange = { TakimiScanEnhancer.setManualAdjustments(warmth = it, preferenceStore = prefStore) },
                    valueRange = -30f..30f,
                )
            }
        }
    }

    // KMK -->
    val viewer by screenModel.viewerFlow.collectAsState()
    val strip = viewer is WebtoonViewer
    ReaderControlSection(
        stringResource(KMR.strings.takimi_page_processing),
        stringResource(if (strip) KMR.strings.takimi_strip_processing_hint else KMR.strings.takimi_page_processing_hint),
    ) {
        // KMK <--
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // KMK -->
            if (strip) {
                TakimiSheetSwitchRow(
                    title = stringResource(KMR.strings.takimi_strip_gaps),
                    checked = gapTrim,
                    onCheckedChange = { gapTrimPref.set(it) },
                )
                TakimiSheetSwitchRow(
                    title = stringResource(KMR.strings.takimi_strip_seams),
                    checked = seamTrim,
                    onCheckedChange = { seamTrimPref.set(it) },
                )
            }
            // KMK <--
            TakimiSheetSwitchRow(
                title = "Умный AMOLED Ч/Б (только для Ч/Б)",
                checked = smartAmoled,
                onCheckedChange = { smartAmoledPref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Лёгкая резкость сканов",
                checked = sharpen,
                onCheckedChange = { sharpenPref.set(it) },
            )
            FilledTonalButton(
                onClick = { TakimiScanEnhancer.requestChapterReload() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Применить обработку к текущей главе")
            }
        }
    }

    ReaderControlSection("Ночной режим", "Фильтр по расписанию") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TakimiSheetSwitchRow(
                title = "Ночной фильтр ($nightStart:00–$nightEnd:00)",
                checked = nightEnabled,
                onCheckedChange = { nightEnabledPref.set(it) },
            )
            if (nightEnabled) {
                Text(
                    text = "Сила фильтра: ${(nightAlpha * 100).toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                )
                Slider(
                    value = nightAlpha,
                    onValueChange = { nightAlphaPref.set(it.coerceIn(0.05f, 0.65f)) },
                    valueRange = 0.05f..0.65f,
                )
                TakimiSheetSwitchRow(
                    title = "Тёплый янтарный оттенок",
                    checked = nightWarm,
                    onCheckedChange = { nightWarmPref.set(it) },
                )
            }
        }
    }

    ReaderControlSection("Яркость и цветовой фильтр", "Дополнительные настройки изображения") {
        val customBrightness by screenModel.preferences.customBrightness().collectAsState()
        CheckboxItem(
            label = stringResource(MR.strings.pref_custom_brightness),
            pref = screenModel.preferences.customBrightness(),
        )

        if (customBrightness) {
            val customBrightnessValue by screenModel.preferences.customBrightnessValue().collectAsState()
            SliderItem(
                value = customBrightnessValue,
                valueRange = -75..100,
                steps = 0,
                label = stringResource(MR.strings.pref_custom_brightness),
                onChange = { screenModel.preferences.customBrightnessValue().set(it) },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
        }

        val colorFilter by screenModel.preferences.colorFilter().collectAsState()
        CheckboxItem(
            label = stringResource(MR.strings.pref_custom_color_filter),
            pref = screenModel.preferences.colorFilter(),
        )
        if (colorFilter) {
            val colorFilterValue by screenModel.preferences.colorFilterValue().collectAsState()
            SliderItem(
                value = colorFilterValue.red,
                valueRange = 0..255,
                steps = 0,
                label = stringResource(MR.strings.color_filter_r_value),
                onChange = { newRValue ->
                    screenModel.preferences.colorFilterValue().getAndSet {
                        getColorValue(it, newRValue, RED_MASK, 16)
                    }
                },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = colorFilterValue.green,
                valueRange = 0..255,
                steps = 0,
                label = stringResource(MR.strings.color_filter_g_value),
                onChange = { newGValue ->
                    screenModel.preferences.colorFilterValue().getAndSet {
                        getColorValue(it, newGValue, GREEN_MASK, 8)
                    }
                },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = colorFilterValue.blue,
                valueRange = 0..255,
                steps = 0,
                label = stringResource(MR.strings.color_filter_b_value),
                onChange = { newBValue ->
                    screenModel.preferences.colorFilterValue().getAndSet {
                        getColorValue(it, newBValue, BLUE_MASK, 0)
                    }
                },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )
            SliderItem(
                value = colorFilterValue.alpha,
                valueRange = 0..255,
                steps = 0,
                label = stringResource(MR.strings.color_filter_a_value),
                onChange = { newAValue ->
                    screenModel.preferences.colorFilterValue().getAndSet {
                        getColorValue(it, newAValue, ALPHA_MASK, 24)
                    }
                },
                pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            )

            val colorFilterMode by screenModel.preferences.colorFilterMode().collectAsState()
            SettingsChipRow(MR.strings.pref_color_filter_mode) {
                ColorFilterMode.mapIndexed { index, it ->
                    FilterChip(
                        selected = colorFilterMode == index,
                        onClick = { screenModel.preferences.colorFilterMode().set(index) },
                        label = { Text(stringResource(it.first)) },
                    )
                }
            }
        }

        CheckboxItem(
            label = stringResource(MR.strings.pref_grayscale),
            pref = screenModel.preferences.grayscale(),
        )
        CheckboxItem(
            label = stringResource(MR.strings.pref_inverted_colors),
            pref = screenModel.preferences.invertedColors(),
        )
    }
}

private fun getColorValue(currentColor: Int, color: Int, mask: Long, bitShift: Int): Int {
    return (color shl bitShift) or (currentColor and mask.inv().toInt())
}
private const val ALPHA_MASK: Long = 0xFF000000
private const val RED_MASK: Long = 0x00FF0000
private const val GREEN_MASK: Long = 0x0000FF00
private const val BLUE_MASK: Long = 0x000000FF
