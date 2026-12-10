package eu.kanade.presentation.more

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NewReleases
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.widget.SettingsNavigationTile
import eu.kanade.presentation.more.settings.widget.SettingsSectionTitle
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import eu.kanade.tachiyomi.util.system.openInBrowser
import exh.pref.DelegateSourcePreferences
import exh.source.ExhPreferences
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.TextButton
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun MoreScreen(
    downloadQueueStateProvider: () -> DownloadQueueState,
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    // SY -->
    showNavUpdates: Boolean,
    showNavHistory: Boolean,
    // SY <--
    onClickDownloadQueue: () -> Unit,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickDataAndStorage: () -> Unit,
    onClickSettings: () -> Unit,
    onClickAbout: () -> Unit,
    onClickBatchAdd: () -> Unit,
    onClickUpdates: () -> Unit,
    onClickHistory: () -> Unit,
    // KMK -->
    onClickLibraryUpdateErrors: () -> Unit,
    // KMK <--
) {
    val uriHandler = LocalUriHandler.current
    // SY -->
    val exhPreferences = remember { Injekt.get<ExhPreferences>() }
    val delegateSourcePreferences = remember { Injekt.get<DelegateSourcePreferences>() }
    // SY <--
    // KMK -->
    val showBatchAdd = exhPreferences.isHentaiEnabled().get() || delegateSourcePreferences.delegateSources().get()

    Scaffold { contentPadding ->
        ScrollbarLazyColumn(
            // KMK: use contentPadding as preferable padding for ScrollbarLazyColumn when not using stickyHeader
            contentPadding = contentPadding,
        ) {
            item(key = "brand") { LogoHeader() }
            item(key = "settings") {
                SettingsNavigationTile(
                    title = stringResource(MR.strings.label_settings),
                    subtitle = "Внешний вид, читалка, библиотека и TakimiSU",
                    icon = Icons.Outlined.Settings,
                    featured = true,
                    onClick = onClickSettings,
                )
            }
            item(key = "downloads") {
                val downloadQueueState = downloadQueueStateProvider()
                val subtitle = when (downloadQueueState) {
                    DownloadQueueState.Stopped -> "Управление загрузками глав"
                    is DownloadQueueState.Paused -> {
                        val pending = downloadQueueState.pending
                        if (pending == 0) {
                            stringResource(MR.strings.paused)
                        } else {
                            "${stringResource(MR.strings.paused)} • ${pluralStringResource(MR.plurals.download_queue_summary, count = pending, pending)}"
                        }
                    }
                    is DownloadQueueState.Downloading -> {
                        val pending = downloadQueueState.pending
                        pluralStringResource(MR.plurals.download_queue_summary, count = pending, pending)
                    }
                }
                SettingsNavigationTile(
                    title = stringResource(MR.strings.label_download_queue),
                    subtitle = subtitle,
                    icon = Icons.Outlined.GetApp,
                    tonalBackground = false,
                    featured = downloadQueueState != DownloadQueueState.Stopped,
                    onClick = onClickDownloadQueue,
                )
            }
            item(key = "modes_heading") { SettingsSectionTitle("Режимы работы") }
            item(key = "modes") {
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Column {
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.label_downloaded_only),
                            subtitle = stringResource(MR.strings.downloaded_only_summary),
                            icon = Icons.Outlined.CloudOff,
                            checked = downloadedOnly,
                            onCheckedChanged = onDownloadedOnlyChange,
                        )
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.pref_incognito_mode),
                            subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                            icon = rememberAnimatedVectorPainter(
                                AnimatedImageVector.animatedVectorResource(R.drawable.anim_incognito),
                                incognitoMode,
                            ),
                            checked = incognitoMode,
                            onCheckedChanged = onIncognitoModeChange,
                        )
                    }
                }
            }
            item(key = "activity_heading") { SettingsSectionTitle("Библиотека и активность") }
            if (!showNavUpdates) {
                item(key = "updates") {
                    SettingsNavigationTile(
                        tonalBackground = false,
                        title = stringResource(MR.strings.label_recent_updates),
                        subtitle = "Новые главы в библиотеке",
                        icon = Icons.Outlined.NewReleases,
                        last = false,
                        onClick = onClickUpdates,
                    )
                }
            }
            if (!showNavHistory) {
                item(key = "history") {
                    SettingsNavigationTile(
                        tonalBackground = false,
                        title = stringResource(MR.strings.label_recent_manga),
                        subtitle = "Продолжить недавнее чтение",
                        icon = Icons.Outlined.History,
                        first = showNavUpdates,
                        last = false,
                        onClick = onClickHistory,
                    )
                }
            }
            item(key = "categories") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(MR.strings.categories),
                    subtitle = "Полки, порядок и автоматические правила",
                    icon = Icons.AutoMirrored.Outlined.Label,
                    first = showNavUpdates && showNavHistory,
                    last = false,
                    onClick = onClickCategories,
                )
            }
            item(key = "stats") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(MR.strings.label_stats),
                    subtitle = "Время чтения, активность и предпочтения",
                    icon = Icons.Outlined.QueryStats,
                    first = false,
                    last = !showBatchAdd,
                    onClick = onClickStats,
                )
            }
            if (showBatchAdd) {
                item(key = "batch_add") {
                    SettingsNavigationTile(
                        tonalBackground = false,
                        title = stringResource(SYMR.strings.eh_batch_add),
                        subtitle = "Добавление нескольких тайтлов",
                        icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        first = false,
                        onClick = onClickBatchAdd,
                    )
                }
            }
            item(key = "maintenance_heading") { SettingsSectionTitle("Данные и обслуживание") }
            item(key = "storage") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(MR.strings.label_data_storage),
                    subtitle = "Резервные копии, синхронизация и память",
                    icon = Icons.Outlined.Storage,
                    last = false,
                    onClick = onClickDataAndStorage,
                )
            }
            item(key = "errors") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(KMR.strings.option_label_library_update_errors),
                    subtitle = "Проблемы последнего обновления",
                    icon = Icons.Outlined.ErrorOutline,
                    first = false,
                    last = false,
                    onClick = onClickLibraryUpdateErrors,
                )
            }
            item(key = "about") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(MR.strings.pref_category_about),
                    subtitle = "Версия приложения и сведения",
                    icon = Icons.Outlined.Info,
                    first = false,
                    last = false,
                    onClick = onClickAbout,
                )
            }
            item(key = "help") {
                SettingsNavigationTile(
                    tonalBackground = false,
                    title = stringResource(MR.strings.label_help),
                    subtitle = "Справка и ответы на вопросы",
                    icon = Icons.AutoMirrored.Outlined.HelpOutline,
                    first = false,
                    onClick = { uriHandler.openUri(Constants.URL_HELP) },
                )
            }
        }
    }
    // KMK <--
}

// KMK -->
@Composable
fun Sponsor() {
    val context = LocalContext.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = MaterialTheme.padding.medium),
        horizontalArrangement = Arrangement.Center,
    ) {
        TextButton(
            onClick = { context.openInBrowser(Constants.SPONSOR) },
            modifier = Modifier
                .border(
                    width = 2.dp,
                    color = MaterialTheme.colorScheme.primary,
                    shape = MaterialTheme.shapes.small,
                ),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Filled.Favorite,
                    contentDescription = stringResource(KMR.strings.sponsor_me),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = stringResource(KMR.strings.sponsor_me),
                    color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun SponsorPreview() {
    TachiyomiPreviewTheme {
        Surface(
            modifier = Modifier
                .fillMaxWidth(),
            color = MaterialTheme.colorScheme.surface,
            shadowElevation = 0.dp,
        ) {
            Sponsor()
        }
    }
}
// KMK <--
