package eu.kanade.presentation.reader.settings

import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.presentation.more.settings.widget.ListPreferenceWidget
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.CheckboxItem
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SliderItem
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

@Composable
internal fun ReadingModePage(screenModel: ReaderSettingsScreenModel) {
    val manga by screenModel.mangaFlow.collectAsState()

    // KMK -->
    val active by screenModel.modeFlow.collectAsState()
    val automatic by screenModel.preferences.useAutoWebtoon().collectAsState()
    // KMK <--
    val readingMode = remember(manga) { ReadingMode.fromPreference(manga?.readingMode?.toInt()) }
    ReaderControlSection(
        stringResource(MR.strings.pref_category_for_this_series),
        "Режим и ориентация сохраняются для этого тайтла",
    ) {
        ListPreferenceWidget(
            title = stringResource(MR.strings.pref_category_reading_mode),
            // KMK -->
            subtitle = when {
                readingMode != ReadingMode.DEFAULT -> stringResource(readingMode.stringRes)
                active.automatic -> stringResource(KMR.strings.takimi_auto_strip_active)
                else -> stringResource(KMR.strings.takimi_inherited_mode, stringResource(active.mode.stringRes))
            },
            // KMK <--
            value = readingMode,
            entries = ReadingMode.entries.associateWith { stringResource(it.stringRes) },
            icon = null,
            onValueChange = screenModel.onChangeReadingMode,
        )
        val orientation = remember(manga) { ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt()) }
        ListPreferenceWidget(
            title = stringResource(MR.strings.rotation_type),
            subtitle = stringResource(orientation.stringRes),
            value = orientation,
            entries = ReaderOrientation.entries.associateWith { stringResource(it.stringRes) },
            icon = null,
            onValueChange = screenModel.onChangeOrientation,
        )
    }

    // KMK -->
    SwitchPreferenceWidget(
        title = stringResource(KMR.strings.takimi_auto_strip),
        subtitle = stringResource(
            if (readingMode == ReadingMode.DEFAULT) KMR.strings.takimi_auto_strip_hint else KMR.strings.takimi_auto_strip_manual,
        ),
        checked = automatic,
        onCheckedChanged = screenModel.preferences.useAutoWebtoon()::set,
    )
    // KMK <--

    val viewer by screenModel.viewerFlow.collectAsState()
    // KMK --> A series may inherit its mode or switch to webtoon automatically.
    val strip = viewer as? WebtoonViewer
    if (strip != null) {
        WebtoonViewerSettings(screenModel, continuous = strip.isContinuous)
    } else {
        // KMK <--
        PagerViewerSettings(screenModel)
    }
}

@Composable
private fun PagerViewerSettings(screenModel: ReaderSettingsScreenModel) {
    HeadingItem(MR.strings.pager_viewer)

    ReaderControlSection("Зоны нажатия", "Перелистывание и инверсия управления") {
        val navigationModePager by screenModel.preferences.navigationModePager().collectAsState()
        val pagerNavInverted by screenModel.preferences.pagerNavInverted().collectAsState()
        TapZonesItems(
            selected = navigationModePager,
            onSelect = screenModel.preferences.navigationModePager()::set,
            invertMode = pagerNavInverted,
            onSelectInvertMode = screenModel.preferences.pagerNavInverted()::set,
        )
    }

    HeadingItem("Масштаб и отображение страниц")
    val imageScaleType by screenModel.preferences.imageScaleType().collectAsState()
    SettingsChipRow(MR.strings.pref_image_scale_type) {
        ReaderPreferences.ImageScaleType.forEachIndexed { index, it ->
            FilterChip(
                selected = imageScaleType == index + 1,
                onClick = { screenModel.preferences.imageScaleType().set(index + 1) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    val zoomStart by screenModel.preferences.zoomStart().collectAsState()
    SettingsChipRow(MR.strings.pref_zoom_start) {
        ReaderPreferences.ZoomStart.forEachIndexed { index, it ->
            FilterChip(
                selected = zoomStart == index + 1,
                onClick = { screenModel.preferences.zoomStart().set(index + 1) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    // SY -->
    val pageLayout by screenModel.preferences.pageLayout().collectAsState()
    SettingsChipRow(SYMR.strings.page_layout) {
        ReaderPreferences.PageLayouts.forEachIndexed { index, it ->
            FilterChip(
                selected = pageLayout == index,
                onClick = { screenModel.preferences.pageLayout().set(index) },
                label = { Text(stringResource(it)) },
            )
        }
    }
    // SY <--

    // KMK -->
    CheckboxItem(
        label = stringResource(KMR.strings.pref_viewer_nav_smaller_tap_zone),
        pref = screenModel.preferences.smallerTapZone(),
    )
    // KMK <--

    CheckboxItem(
        label = stringResource(MR.strings.pref_crop_borders),
        pref = screenModel.preferences.cropBorders(),
    )

    // KMK -->
    if (imageScaleType in ReaderPreferences.zoomWideImagesAllowedList) {
        // KMK <--
        CheckboxItem(
            label = stringResource(MR.strings.pref_landscape_zoom),
            pref = screenModel.preferences.landscapeZoom(),
        )
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_navigate_pan),
        pref = screenModel.preferences.navigateToPan(),
    )

    HeadingItem("Развороты и широкие страницы")
    val dualPageSplitPaged by screenModel.preferences.dualPageSplitPaged().collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = screenModel.preferences.dualPageSplitPaged(),
    )

    if (dualPageSplitPaged) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = screenModel.preferences.dualPageInvertPaged(),
        )
    }

    val dualPageRotateToFit by screenModel.preferences.dualPageRotateToFit().collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = screenModel.preferences.dualPageRotateToFit(),
    )

    if (dualPageRotateToFit) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = screenModel.preferences.dualPageRotateToFitInvert(),
        )
    }

    // SY -->
    CheckboxItem(
        label = stringResource(MR.strings.pref_page_transitions),
        pref = screenModel.preferences.pageTransitionsPager(),
    )

    CheckboxItem(
        label = stringResource(SYMR.strings.invert_double_pages),
        pref = screenModel.preferences.invertDoublePages(),
    )

    // KMK -->
    HeadingItem("Управление масштабом")
    CheckboxItem(
        label = stringResource(KMR.strings.pref_paged_disable_zoom_in),
        pref = screenModel.preferences.pagedDisableZoomIn(),
    )
    val pagedDisableZoomIn by screenModel.preferences.pagedDisableZoomIn().collectAsState()
    if (!pagedDisableZoomIn) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_double_tap_zoom),
            pref = screenModel.preferences.pagedDoubleTapZoomEnabled(),
        )
    }
    // KMK <--

    val centerMarginType by screenModel.preferences.centerMarginType().collectAsState()
    SettingsChipRow(SYMR.strings.pref_center_margin) {
        ReaderPreferences.CenterMarginTypes.forEachIndexed { index, it ->
            FilterChip(
                selected = centerMarginType == index,
                onClick = { screenModel.preferences.centerMarginType().set(index) },
                label = { Text(stringResource(it)) },
            )
        }
    }
    // SY <--
}

@Composable
private fun WebtoonViewerSettings(
    screenModel: ReaderSettingsScreenModel,
    // KMK -->
    continuous: Boolean,
    // KMK <--
) {
    val numberFormat = remember { NumberFormat.getPercentInstance() }

    // KMK -->
    HeadingItem(if (continuous) MR.strings.webtoon_viewer else MR.strings.vertical_plus_viewer)
    val crop = if (continuous) screenModel.preferences.cropBordersWebtoon() else screenModel.preferences.cropBordersContinuousVertical()
    val enabled by crop.collectAsState()
    SwitchPreferenceWidget(
        title = stringResource(if (continuous) KMR.strings.takimi_strip_crop else MR.strings.pref_crop_borders),
        subtitle = stringResource(if (continuous) KMR.strings.takimi_strip_crop_hint else KMR.strings.takimi_gapped_crop_hint),
        checked = enabled,
        onCheckedChanged = crop::set,
    )
    // KMK <--

    ReaderControlSection("Зоны нажатия", "Управление вертикальной лентой") {
        val navigationModeWebtoon by screenModel.preferences.navigationModeWebtoon().collectAsState()
        val webtoonNavInverted by screenModel.preferences.webtoonNavInverted().collectAsState()
        TapZonesItems(
            selected = navigationModeWebtoon,
            onSelect = screenModel.preferences.navigationModeWebtoon()::set,
            invertMode = webtoonNavInverted,
            onSelectInvertMode = screenModel.preferences.webtoonNavInverted()::set,
        )
    }

    // KMK -->
    val webtoonScaleTypePref = screenModel.preferences.webtoonScaleType()
    val webtoonScaleType by webtoonScaleTypePref.collectAsState()
    val webtoonSmartScaleLongStripGap by screenModel.preferences.longStripGapSmartScale().collectAsState()
    if (continuous || webtoonSmartScaleLongStripGap) {
        SettingsChipRow(KMR.strings.pref_webtoon_scale_type) {
            ReaderPreferences.WebtoonScaleType.entries.forEach { scaleType ->
                FilterChip(
                    selected = webtoonScaleType == scaleType,
                    onClick = { webtoonScaleTypePref.set(scaleType) },
                    label = { Text(stringResource(scaleType.titleRes)) },
                )
            }
        }
    }
    // KMK <--

    val webtoonSidePadding by screenModel.preferences.webtoonSidePadding().collectAsState()
    SliderItem(
        value = webtoonSidePadding,
        valueRange = ReaderPreferences.let { it.WEBTOON_PADDING_MIN..it.WEBTOON_PADDING_MAX },
        label = stringResource(MR.strings.pref_webtoon_side_padding),
        valueString = numberFormat.format(webtoonSidePadding / 100f),
        onChange = {
            screenModel.preferences.webtoonSidePadding().set(it)
        },
        pillColor = MaterialTheme.colorScheme.surfaceContainerHighest,
    )

    // KMK -->
    CheckboxItem(
        label = stringResource(KMR.strings.pref_viewer_nav_smaller_tap_zone),
        pref = screenModel.preferences.smallerTapZone(),
    )
    // KMK <--

    // SY -->
    CheckboxItem(
        label = stringResource(SYMR.strings.pref_smooth_scroll),
        pref = screenModel.preferences.smoothAutoScroll(),
    )

    CheckboxItem(
        label = stringResource(MR.strings.pref_page_transitions),
        pref = screenModel.preferences.pageTransitionsWebtoon(),
    )
    // SY <--

    val dualPageSplitWebtoon by screenModel.preferences.dualPageSplitWebtoon().collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = screenModel.preferences.dualPageSplitWebtoon(),
    )

    if (dualPageSplitWebtoon) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = screenModel.preferences.dualPageInvertWebtoon(),
        )
    }

    val dualPageRotateToFitWebtoon by screenModel.preferences.dualPageRotateToFitWebtoon().collectAsState()
    CheckboxItem(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = screenModel.preferences.dualPageRotateToFitWebtoon(),
    )

    if (dualPageRotateToFitWebtoon) {
        CheckboxItem(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = screenModel.preferences.dualPageRotateToFitInvertWebtoon(),
        )
    }

    CheckboxItem(
        label = stringResource(MR.strings.pref_double_tap_zoom),
        pref = screenModel.preferences.webtoonDoubleTapZoomEnabled(),
    )
    // KMK -->
    CheckboxItem(
        label = stringResource(KMR.strings.pref_pinch_to_zoom),
        pref = screenModel.preferences.webtoonPinchToZoomEnabled(),
    )
    // KMK <--
    CheckboxItem(
        label = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
        pref = screenModel.preferences.webtoonDisableZoomOut(),
    )
}

@Composable
private fun TapZonesItems(
    selected: Int,
    onSelect: (Int) -> Unit,
    invertMode: ReaderPreferences.TappingInvertMode,
    onSelectInvertMode: (ReaderPreferences.TappingInvertMode) -> Unit,
) {
    SettingsChipRow(MR.strings.pref_viewer_nav) {
        ReaderPreferences.TapZones.forEachIndexed { index, it ->
            FilterChip(
                selected = selected == index,
                onClick = { onSelect(index) },
                label = { Text(stringResource(it)) },
            )
        }
    }

    if (selected != 5) {
        SettingsChipRow(MR.strings.pref_read_with_tapping_inverted) {
            ReaderPreferences.TappingInvertMode.entries.forEach {
                FilterChip(
                    selected = it == invertMode,
                    onClick = { onSelectInvertMode(it) },
                    label = { Text(stringResource(it.titleRes)) },
                )
            }
        }
    }
}
