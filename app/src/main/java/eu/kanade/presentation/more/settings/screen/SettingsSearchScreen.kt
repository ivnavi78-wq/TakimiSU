package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.paddingFromBaseline
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.UpIcon
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.more.settings.screen.data.CreateBackupScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.connections.ConnectionsManager
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.ui.library.TakimiReleaseCalendarScreen
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.tachiyomi.ui.stats.StatsScreen
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.util.runOnEnterKeyPressed
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen
import tachiyomi.presentation.core.util.collectAsState as collectPreference

class SettingsSearchScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val softKeyboardController = LocalSoftwareKeyboardController.current
        val focusManager = LocalFocusManager.current
        val focusRequester = remember { FocusRequester() }
        val listState = rememberLazyListState()
        val textFieldState = rememberTextFieldState()
        // KMK -->
        var activeDialog by rememberSaveable { mutableStateOf<TakimiHubDialog?>(null) }
        activeDialog?.Content { activeDialog = null }
        // KMK <--
        val isDragged by listState.interactionSource.collectIsDraggedAsState()

        // Hide keyboard on change screen
        DisposableEffect(Unit) {
            onDispose {
                softKeyboardController?.hide()
            }
        }

        // Only a user drag should dismiss the keyboard, not a programmatic scroll.
        LaunchedEffect(isDragged) {
            if (isDragged) {
                focusManager.clearFocus()
            }
        }

        // Returning from a result should preserve the query without reopening the keyboard.
        LaunchedEffect(focusRequester) {
            if (textFieldState.text.isEmpty()) focusRequester.requestFocus()
        }
        Scaffold(
            topBar = {
                Column {
                    TopAppBar(
                        navigationIcon = {
                            val canPop = remember { navigator.canPop }
                            if (canPop) {
                                IconButton(onClick = navigator::pop) {
                                    UpIcon()
                                }
                            }
                        },
                        title = {
                            BasicTextField(
                                state = textFieldState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(focusRequester)
                                    .runOnEnterKeyPressed(action = focusManager::clearFocus),
                                textStyle = MaterialTheme.typography.bodyLarge
                                    .copy(color = MaterialTheme.colorScheme.onSurface),
                                lineLimits = TextFieldLineLimits.SingleLine,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                onKeyboardAction = { focusManager.clearFocus() },
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                decorator = {
                                    if (textFieldState.text.isEmpty()) {
                                        Text(
                                            text = stringResource(MR.strings.action_search_settings),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                    }
                                    it()
                                },
                            )
                        },
                        actions = {
                            if (textFieldState.text.isNotEmpty()) {
                                IconButton(onClick = { textFieldState.clearText() }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Close,
                                        // KMK -->
                                        contentDescription = stringResource(KMR.strings.takimi_settings_clear_query),
                                        // KMK <--
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                    )
                    HorizontalDivider()
                }
            },
        ) { contentPadding ->
            SearchResult(
                searchKey = textFieldState.text.toString(),
                listState = listState,
                contentPadding = contentPadding,
            ) { result ->
                focusManager.clearFocus()
                softKeyboardController?.hide()
                // KMK -->
                if (result.dialog != null) {
                    activeDialog = result.dialog
                    return@SearchResult
                }
                // KMK <--
                SearchableSettings.pendingSearchTarget = result.highlightKey?.let {
                    SettingsSearchTarget(result.route.key, it, result.highlightGroup, result.isHeader)
                }
                // KMK --> Use the same full-screen statistics route as the settings landing page.
                if (navigator.canPop || result.route is StatsScreen) {
                    // KMK <--
                    navigator.push(result.route)
                } else {
                    // Keep the existing two-pane root navigation behavior.
                    navigator.replace(result.route)
                }
            }
        }
    }
}

@Composable
private fun SearchResult(
    searchKey: String,
    modifier: Modifier = Modifier,
    listState: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(),
    onItemClick: (SearchResultItem) -> Unit,
) {
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    // KMK --> Keep route identities stable across keystrokes and avoid composing any destination here.
    val settingsLabel = stringResource(MR.strings.label_settings)
    val pages = listOf(
        SearchResultItem(SettingsTakimiScreen, "TakimiSU", settingsLabel, null, ""),
        SearchResultItem(remember { StatsScreen() }, stringResource(MR.strings.label_stats), settingsLabel, null, ""),
        SearchResultItem(remember { AboutScreen() }, stringResource(MR.strings.pref_category_about), settingsLabel, null, ""),
    )
    // KMK <--
    val result = if (searchKey.isBlank()) {
        // Show section shortcuts without composing the preference bodies.
        settingScreens.filter(SearchableSettings::isEnabled).map { screen ->
            SearchResultItem(
                route = screen,
                title = stringResource(screen.getTitleRes()),
                breadcrumbs = stringResource(MR.strings.label_settings),
                highlightKey = null,
                searchDescription = "",
            )
        } + pages + takimiSearchSections
    } else {
        val index = getIndex()
        val query = remember(searchKey) { SettingsSearchQuery(searchKey) }
        // KMK --> Reuse the screen identity while typing. Do not open a backup picker or start a repair from search.
        val freezeLabel = stringResource(KMR.strings.takimi_freeze_review)
        val errorsLabel = stringResource(KMR.strings.takimi_settings_error_log)
        val actions = remember(freezeLabel, errorsLabel) {
            listOf(
                SearchResultItem(
                    route = CreateBackupScreen(reviewOnOpen = true),
                    title = freezeLabel,
                    breadcrumbs = "TakimiSU",
                    highlightKey = null,
                    searchDescription = "бэкап резервная копия частичная заморозка сверить отметки старые привязки tachibk",
                ),
                SearchResultItem(
                    route = LibraryUpdateErrorScreen(),
                    title = errorsLabel,
                    breadcrumbs = "TakimiSU",
                    highlightKey = null,
                    searchDescription = "умная починка старый адрес URL перенос 404 ошибки обновления библиотеки",
                ),
            )
        }
        // KMK <--
        // KMK -->
        val diagnostics = diagnosticSearchResults()
        val nativeBackup = SearchResultItem(
            SettingsDataScreen,
            stringResource(KMR.strings.takimi_settings_native_backup),
            settingsLabel,
            null,
            "tachibk",
        )
        // KMK <--
        index.asSequence()
            .flatMap { settingsData ->
                settingsData.contents.asSequence()
                    .filter { it.enabled && it.title.isNotBlank() }
                    .flatMap { preference ->
                        when (preference) {
                            is Preference.PreferenceGroup -> preference.preferenceItems.asSequence()
                                .filter { it.enabled && it.title.isNotBlank() }
                                .map { preference.title to it }
                            is Preference.PreferenceItem<*, *> -> sequenceOf(null to preference)
                        }
                    }
                    .filterNot { it.second is Preference.PreferenceItem.InfoPreference }
                    .flatMap { (categoryTitle, preference) ->
                        val aliases = (preference as? Preference.PreferenceItem.CustomPreference)?.searchAliases.orEmpty()
                        (listOf(preference.title) + aliases).distinct().asSequence().map { title ->
                            SearchResultItem(
                                route = settingsData.route,
                                title = title,
                                breadcrumbs = getLocalizedBreadcrumb(settingsData.title, categoryTitle, isLtr),
                                highlightKey = preference.title,
                                highlightGroup = categoryTitle,
                                searchDescription = preference.subtitle?.toString().orEmpty(),
                            )
                        }
                    }
            }
            .plus(
                index.asSequence().flatMap { section ->
                    section.contents.asSequence()
                        .filterIsInstance<Preference.PreferenceGroup>()
                        .filter { it.enabled && it.title.isNotBlank() }
                        .map { group ->
                            SearchResultItem(section.route, group.title, getLocalizedBreadcrumb(settingsLabel, section.title, isLtr), group.title, "", isHeader = true)
                        }
                },
            )
            .plus(
                index.asSequence().map { section ->
                    SearchResultItem(section.route, section.title, settingsLabel, null, "")
                },
            )
            // KMK -->
            .plus(pages)
            .plus(actions)
            .plus(nativeBackup)
            .plus(diagnostics)
            // KMK <--
            .plus(takimiSearchSections)
            .plus(takimiSearchResults(isLtr))
            .mapNotNull { item ->
                query.rank(item.title, "${item.breadcrumbs} ${item.searchDescription}")?.let { it to item }
            }
            .sortedBy { it.first }
            .map { it.second }
            .distinctBy { it.stableKey }
            .toList()
    }

    // One list owns the scroll state; do not animate two competing lists on each keystroke.
    var previousQuery by rememberSaveable { mutableStateOf(searchKey) }
    LaunchedEffect(searchKey) {
        if (previousQuery != searchKey) {
            previousQuery = searchKey
            if (result.isNotEmpty()) listState.scrollToItem(0)
        }
    }

    when {
        result.isEmpty() -> {
            EmptyScreen(stringResource(MR.strings.no_results_found))
        }
        else -> {
            LazyColumn(
                modifier = modifier.fillMaxSize(),
                state = listState,
                contentPadding = contentPadding,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                items(
                    items = result,
                    key = { item -> item.stableKey },
                ) { item ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 2.dp)
                            .clip(RoundedCornerShape(16.dp))
                            // KMK -->
                            .clickable(role = Role.Button) { onItemClick(item) }
                            // KMK <--
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = item.title,
                            overflow = TextOverflow.Ellipsis,
                            maxLines = 2,
                            fontWeight = FontWeight.Medium,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = item.breadcrumbs,
                            modifier = Modifier.paddingFromBaseline(top = 16.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

// KMK -->
@Composable
private fun diagnosticSearchResults(): List<SearchResultItem> {
    val consent by remember { LibraryUpdateSummary.consentPreference(Injekt.get<PreferenceStore>()) }.collectPreference()
    val path = stringResource(KMR.strings.takimi_diagnostics_entry)
    val enabled = consent.isNotEmpty()
    val toggle = stringResource(if (enabled) KMR.strings.takimi_diagnostics_disable else KMR.strings.takimi_diagnostics_enable)
    val switch = SearchResultItem(SettingsTakimiDiagnosticsScreen, toggle, path, null, "")
    if (!enabled) return listOf(switch)
    return listOf(switch) + DiagnosticSection.entries.map { section ->
        val label = when (section) {
            DiagnosticSection.EXPORT -> KMR.strings.takimi_diagnostics_export
            DiagnosticSection.UPDATE -> KMR.strings.takimi_update_log_title
            DiagnosticSection.METRICS -> KMR.strings.takimi_diagnostics_automatic
            DiagnosticSection.PROBES -> KMR.strings.takimi_diagnostics_performance
            DiagnosticSection.CHECKS -> KMR.strings.takimi_diagnostics_checks
            DiagnosticSection.CLEAR -> KMR.strings.takimi_diagnostics_clear
        }
        val title = stringResource(label)
        val description = when (section) {
            DiagnosticSection.EXPORT -> stringResource(KMR.strings.takimi_diagnostics_preview)
            DiagnosticSection.UPDATE -> stringResource(KMR.strings.takimi_diagnostics_update_reference)
            DiagnosticSection.METRICS -> "все метрики замеры кадры"
            DiagnosticSection.PROBES -> "измерить чтение библиотеки снимок памяти"
            DiagnosticSection.CHECKS -> "ручные отметки ${SettingsTakimiDiagnosticsScreen.checkLabels}"
            DiagnosticSection.CLEAR -> "очистить все результаты"
        }
        SearchResultItem(SettingsTakimiDiagnosticsScreen, title, path, title, description, highlightGroup = section.name)
    }
}
// KMK <--

@Composable
@NonRestartableComposable
private fun getIndex(): List<SettingsData> {
    // KMK --> The Discord subpage is only reachable from a connected account.
    val discord = remember { Injekt.get<ConnectionsManager>().discord }
    val loggedIn by discord.isLoggedInFlow.collectAsState(discord.isLogged)
    val screens = if (loggedIn) settingScreens + SettingsDiscordScreen else settingScreens
    // KMK <--
    return screens
        // SY -->
        .filter(SearchableSettings::isEnabled)
        // SY <--
        .map { screen ->
            SettingsData(
                title = stringResource(if (screen === SettingsDiscordScreen) KMR.strings.connections_discord else screen.getTitleRes()),
                route = screen,
                contents = if (screen === SettingsDiscordScreen) SettingsDiscordScreen.searchPreferences() else screen.getPreferences(),
            )
        }
}

private fun getLocalizedBreadcrumb(path: String, node: String?, isLtr: Boolean): String {
    return if (node == null) {
        path
    } else {
        if (isLtr) {
            // This locale reads left to right.
            "$path > $node"
        } else {
            // This locale reads right to left.
            "$node < $path"
        }
    }
}

private val settingScreens = listOf(
    SettingsAppearanceScreen,
    SettingsLibraryScreen,
    SettingsReaderScreen,
    SettingsDownloadScreen,
    SettingsTrackingScreen,
    // AM (CONNECTIONS) -->
    SettingsConnectionScreen,
    // <-- AM (CONNECTIONS)
    SettingsBrowseScreen,
    SettingsDataScreen,
    SettingsSecurityScreen,
    // SY -->
    SettingsEhScreen,
    SettingsMangadexScreen,
    // SY <--
    SettingsAdvancedScreen,
)

// Index destinations, not their composable bodies: opening search must not start
// scheduler checks, register backup activity-result launchers or load dialogs.
private val takimiSearchSections = listOf(
    SearchResultItem(
        route = SettingsTakimiRadarScreen,
        title = "Радар и источники",
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Автоскан, пакетный скан, лимит источников, фильтр категорий, приоритетные источники, cooldown, кэш, игнор-лист",
    ),
    SearchResultItem(
        route = SettingsTakimiLibraryScreen,
        title = "Библиотека, автоправила и аудит",
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Библиотека и автоправила, Библиотека, правила и аудит, Автозаморозка, авто-заморозка, правила категорий, дубли, бейджи обложек, закрепление, оценка, заметки, Circuit Breaker, параллельных источников",
    ),
    SearchResultItem(
        route = SettingsTakimiReaderScreen,
        title = "Читалка, плавность и сканы",
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Читалка и обработка сканов, Читалка, 144 Гц и сканы, Круиз-контроль, автоскролл, герцовка, 144 Гц, FPS, GPU-пресет, AMOLED, резкость, разделитель глав, ETA, переводчик, баннеры",
    ),
    SearchResultItem(
        route = SettingsTakimiNetworkScreen,
        title = "Сеть, предзагрузка и очистка",
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Сеть и автоочистка, Умное окно обновления, расписание автообновления, календарь релизов, автоповтор, троттлинг, авто-докачка, Wi-Fi, автоочистка",
    ),
    SearchResultItem(
        route = SettingsTakimiDiagnosticsScreen,
        title = "Диагностика и замеры",
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Скорость обновления библиотеки, производительность, память, проверка устройства, экспорт отчёта JSON",
    ),
    SearchResultItem(
        route = SettingsTakimiBackupScreen,
        title = TakimiSettingsGroup.BACKUP_SCREEN_TITLE,
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Перенос дополнительных настроек, восстановление, экспорт, импорт, конфиг, .json, буфер обмена",
    ),
    SearchResultItem(
        route = SettingsTakimiScreen,
        title = TakimiHubDialog.MARATHON.label,
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Очередь чтения, плейлист, на вечер",
        dialog = TakimiHubDialog.MARATHON,
    ),
    SearchResultItem(
        route = SettingsTakimiScreen,
        title = TakimiHubDialog.RECOVERY.label,
        breadcrumbs = "TakimiSU",
        highlightKey = null,
        searchDescription = "Журнал миграций, мосты, безопасный повтор восстановления",
        dialog = TakimiHubDialog.RECOVERY,
    ),
)

private val takimiSearchGroups = mapOf<VoyagerScreen, List<String>>(
    SettingsTakimiRadarScreen to listOf(
        TakimiSettingsGroup.RADAR_SCAN,
        TakimiSettingsGroup.RADAR_CACHE,
    ),
    SettingsTakimiLibraryScreen to listOf(
        TakimiSettingsGroup.LIBRARY_UPDATE,
        TakimiSettingsGroup.LIBRARY_RULES,
        TakimiSettingsGroup.LIBRARY_FREEZE,
        TakimiSettingsGroup.LIBRARY_BADGES,
    ),
    SettingsTakimiReaderScreen to listOf(
        TakimiSettingsGroup.READER_ENGINE,
        TakimiSettingsGroup.READER_SCANS,
        TakimiSettingsGroup.READER_SCROLL,
    ),
    SettingsTakimiNetworkScreen to listOf(
        TakimiSettingsGroup.NETWORK_SCHEDULE,
        TakimiSettingsGroup.NETWORK_READER,
        TakimiSettingsGroup.NETWORK_DOWNLOAD,
        TakimiSettingsGroup.NETWORK_CLEANUP,
    ),
    SettingsTakimiBackupScreen to listOf(
        TakimiSettingsGroup.BACKUP_EXPORT,
        TakimiSettingsGroup.BACKUP_IMPORT,
    ),
)

private val takimiSettingsByGroup = TakimiSetting.entries.groupBy { it.group }

internal fun takimiSearchResults(isLtr: Boolean): Sequence<SearchResultItem> = sequence {
    for (section in takimiSearchSections) {
        val sectionPath = getLocalizedBreadcrumb(section.breadcrumbs, section.title, isLtr)
        for (group in takimiSearchGroups[section.route].orEmpty()) {
            yield(
                SearchResultItem(
                    route = section.route,
                    title = group,
                    breadcrumbs = sectionPath,
                    highlightKey = group,
                    isHeader = true,
                    searchDescription = "",
                ),
            )
            val groupPath = getLocalizedBreadcrumb(sectionPath, group, isLtr)
            for (setting in takimiSettingsByGroup[group].orEmpty()) {
                val opensCalendar = setting == TakimiSetting.NETWORK_RELEASE_CALENDAR
                yield(
                    SearchResultItem(
                        route = if (opensCalendar) TakimiReleaseCalendarScreen else section.route,
                        title = setting.title,
                        breadcrumbs = groupPath,
                        highlightKey = setting.title.takeUnless { opensCalendar },
                        highlightGroup = group.takeUnless { opensCalendar },
                        searchDescription = setting.aliases,
                    ),
                )
            }
        }
    }
}

private data class SettingsData(
    val title: String,
    val route: VoyagerScreen,
    val contents: List<Preference>,
)

internal data class SearchResultItem(
    val route: VoyagerScreen,
    val title: String,
    val breadcrumbs: String,
    val highlightKey: String?,
    val searchDescription: String,
    val highlightGroup: String? = null,
    val dialog: TakimiHubDialog? = null,
    val isHeader: Boolean = false,
) {
    val stableKey: String
        get() = listOf(route.key, title, breadcrumbs, highlightKey.orEmpty(), highlightGroup.orEmpty(), isHeader.toString()).joinToString("|") { "${it.length}:$it" }
}
