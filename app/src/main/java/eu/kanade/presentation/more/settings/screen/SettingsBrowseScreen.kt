package eu.kanade.presentation.more.settings.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier

import androidx.compose.runtime.collectAsState as collectFlowAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.fragment.app.FragmentActivity
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.core.preference.asState
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.tachiyomi.ui.category.sources.SourceCategoryScreen
import eu.kanade.tachiyomi.util.system.AuthenticatorUtil.authenticate
import kotlinx.collections.immutable.persistentListOf
import mihon.domain.extension.interactor.GetExtensionStoreCountAsFlow
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

object SettingsBrowseScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsBrowseScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.browse

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        val sourcePreferences = remember { Injekt.get<SourcePreferences>() }
        val getExtensionStoreCountAsFlow = remember { Injekt.get<GetExtensionStoreCountAsFlow>() }

        val reposCount by getExtensionStoreCountAsFlow().collectAsState(0)

        // SY -->
        val scope = rememberCoroutineScope()
        val hideFeedTab by remember { Injekt.get<UiPreferences>().hideFeedTab().asState(scope) }
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        // SY <--
        // KMK -->
        val relatedMangasInOverflow by uiPreferences.expandRelatedMangas().collectAsState()
        // KMK <--
        // TakimiSU -->
        val preferenceStore = remember { Injekt.get<PreferenceStore>() }
        val radarAutoScanPref = remember {
            preferenceStore.getBoolean(SourceRadar.AUTO_SCAN_PREF_KEY, true)
        }
        val radarShowBadgePref = remember {
            preferenceStore.getBoolean(SourceRadar.SHOW_BADGE_PREF_KEY, true)
        }
        val radarMaxSourcesPref = remember {
            preferenceStore.getInt(SourceRadar.MAX_SOURCES_PREF_KEY, 12)
        }
        val radarSameLangPref = remember {
            preferenceStore.getBoolean(SourceRadar.SAME_LANG_ONLY_PREF_KEY, true)
        }
        val radarAutoAfterUpdatePref = remember {
            preferenceStore.getBoolean(SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY, false)
        }
        val radarNotifyBatchPref = remember {
            preferenceStore.getBoolean(SourceRadar.NOTIFY_BATCH_PREF_KEY, true)
        }
        val radarIgnoredPref = remember {
            preferenceStore.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet())
        }
        val radarIgnoredSet by radarIgnoredPref.collectAsState()
        val radarIgnoredSourcesPref = remember {
            preferenceStore.getStringSet(SourceRadar.IGNORED_SOURCES_PREF_KEY, emptySet())
        }
        val radarIgnoredSourcesSet by radarIgnoredSourcesPref.collectAsState()
        val clipboardManager = LocalClipboardManager.current
        var takimiSuBackupStatus by remember { mutableStateOf<String?>(null) }
        val prioritySourcesPref = remember {
            preferenceStore.getString(SourceRadar.PRIORITY_SOURCES_PREF_KEY, "")
        }
        val prioritySourcesVal by prioritySourcesPref.collectAsState()
        var showPrioritySourcesDialog by remember { mutableStateOf(false) }

        val exportFileLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            if (uri != null) {
                val ok = runCatching {
                    val json = SourceRadar.exportTakimiSuConfig(preferenceStore)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray(Charsets.UTF_8))
                    }
                    true
                }.getOrDefault(false)
                takimiSuBackupStatus = if (ok) "Конфиг сохранён в файл" else "Ошибка сохранения файла"
            }
        }

        val importFileLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                val raw = runCatching {
                    context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                }.getOrNull()?.trim().orEmpty()
                takimiSuBackupStatus = if (raw.startsWith("{") && SourceRadar.importTakimiSuConfig(raw, preferenceStore)) {
                    "Конфиг TakimiSU восстановлен из файла"
                } else {
                    "Выбранный файл не является конфигом TakimiSU"
                }
            }
        }

        if (showPrioritySourcesDialog) {
            var draft by remember(prioritySourcesVal) { mutableStateOf(prioritySourcesVal) }
            AlertDialog(
                onDismissRequest = { showPrioritySourcesDialog = false },
                title = { Text("Приоритетные источники Радара") },
                text = {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier.fillMaxWidth(),
                        minLines = 2,
                        maxLines = 4,
                        placeholder = { Text("Например: Senkuro, MangaLib, Remanga") },
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            prioritySourcesPref.set(draft.trim())
                            showPrioritySourcesDialog = false
                        },
                    ) {
                        Text("Сохранить")
                    }
                },
                dismissButton = {
                    TextButton(onClick = { showPrioritySourcesDialog = false }) {
                        Text("Отмена")
                    }
                },
            )
        }
        val radarCachePref = remember {
            preferenceStore.getString(SourceRadar.CACHE_PREF_KEY, "{}")
        }
        val radarCacheRaw by radarCachePref.collectAsState()
        val radarBatchState by SourceRadar.batchState.collectFlowAsState()
        val (cachedTotal, cachedAhead) = remember(radarCacheRaw) {
            SourceRadar.getCacheStats(radarCacheRaw)
        }
        // TakimiSU <--
        return listOf(
            // TakimiSU -->
            Preference.PreferenceGroup(
                title = "Радар источников",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = radarAutoScanPref,
                        title = "Автоскан в карточке тайтла",
                        subtitle = "Искать новые главы на других источниках, если осталось 0–1 непрочитанных",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = radarShowBadgePref,
                        title = "Бейдж ⚡+N на обложках",
                        subtitle = "Показывать метку опережения Радара на карточках и в списке библиотеки",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = radarSameLangPref,
                        title = "Только язык текущего источника",
                        subtitle = "Не тратить запросы на каталоги других языков (источники «Все» остаются)",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = radarAutoAfterUpdatePref,
                        title = "Автоскан после обновления библиотеки",
                        subtitle = "Запускать фоновый Радар по завершении глобального обновления глав",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = radarNotifyBatchPref,
                        title = "Уведомлять после пакетного скана",
                        subtitle = "Показывать системное уведомление со списком найденных опережений",
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = radarMaxSourcesPref,
                        entries = persistentMapOf(
                            4 to "4 источника (быстро)",
                            8 to "8 источников",
                            12 to "12 источников (по умолчанию)",
                            20 to "20 источников (глубокий поиск)",
                        ),
                        title = "Лимит источников за проверку",
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = if (radarBatchState.isRunning) {
                            "Остановить пакетный скан Радара"
                        } else {
                            "Пакетный скан библиотеки"
                        },
                        subtitle = when {
                            radarBatchState.isRunning ->
                                "Проверка: ${radarBatchState.processed} / ${radarBatchState.total} (найдено опережений: ${radarBatchState.foundAhead})"
                            radarBatchState.total > 0 ->
                                "Последний скан: проверено ${radarBatchState.processed}, найдено опережений: ${radarBatchState.foundAhead}"
                            else ->
                                "Проверить все тайтлы с 0–1 непрочитанной главой в фоне"
                        },
                        onClick = {
                            if (radarBatchState.isRunning) {
                                SourceRadar.stopBatchScan()
                            } else {
                                SourceRadar.startBatchScan()
                            }
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Очистить кэш Радара",
                        subtitle = "В кэше: $cachedTotal, с опережением: $cachedAhead",
                        onClick = {
                            SourceRadar.clearCache(preferenceStore)
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Сбросить игнор-лист Радара",
                        subtitle = "Исключено тайтлов: ${radarIgnoredSet.size}",
                        onClick = {
                            SourceRadar.clearIgnored(preferenceStore)
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Сбросить чёрный список источников",
                        subtitle = "Исключено источников: ${radarIgnoredSourcesSet.size}",
                        onClick = {
                            SourceRadar.clearIgnoredSources(preferenceStore)
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Приоритетные источники Радара",
                        subtitle = prioritySourcesVal.ifBlank { "Не заданы (нажмите, чтобы указать любимые источники)" },
                        onClick = { showPrioritySourcesDialog = true },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Сохранить конфиг TakimiSU в файл (.json)",
                        subtitle = takimiSuBackupStatus ?: "Полки, заметки, оценки, закрепы, пресеты сканов и Радар",
                        onClick = { exportFileLauncher.launch("takimisu_config.json") },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Загрузить конфиг TakimiSU из файла (.json)",
                        subtitle = "Восстановить все настройки TakimiSU из выбранного файла",
                        onClick = { importFileLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Экспорт конфига TakimiSU",
                        subtitle = takimiSuBackupStatus ?: "Скопировать настройки Радара и «Живых» полок в буфер",
                        onClick = {
                            val json = SourceRadar.exportTakimiSuConfig(preferenceStore)
                            clipboardManager.setText(AnnotatedString(json))
                            takimiSuBackupStatus = "Конфиг скопирован в буфер обмена"
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Импорт конфига TakimiSU",
                        subtitle = "Восстановить настройки Радара и полок из буфера обмена",
                        onClick = {
                            val raw = clipboardManager.getText()?.text?.trim().orEmpty()
                            takimiSuBackupStatus = if (raw.startsWith("{") && SourceRadar.importTakimiSuConfig(raw, preferenceStore)) {
                                "Конфиг TakimiSU успешно восстановлен"
                            } else {
                                "В буфере нет корректного JSON конфига TakimiSU"
                            }
                        },
                    ),
                ),
            ),
            // TakimiSU <--
            // SY -->
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_sources),
                preferenceItems = persistentListOf(
                    // KMK -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.relatedMangas(),
                        title = stringResource(KMR.strings.pref_source_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_source_related_mangas_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.expandRelatedMangas(),
                        title = stringResource(KMR.strings.pref_expand_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_expand_related_mangas_summary),
                        enabled = sourcePreferences.relatedMangas().get(),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.relatedMangasInOverflow(),
                        enabled = !relatedMangasInOverflow,
                        title = stringResource(KMR.strings.put_related_mangas_in_overflow),
                        subtitle = stringResource(KMR.strings.put_related_mangas_in_overflow_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.showHomeOnRelatedMangas(),
                        title = stringResource(KMR.strings.pref_show_home_on_related_mangas),
                        subtitle = stringResource(KMR.strings.pref_show_home_on_related_mangas_summary),
                        enabled = sourcePreferences.relatedMangas().get(),
                    ),
                    // KMK <--
                    run {
                        val count by sourcePreferences.sourcesTabCategories().collectAsState()
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(MR.strings.action_edit_categories),
                            subtitle = pluralStringResource(MR.plurals.num_categories, count.size, count.size),
                            onClick = {
                                navigator.push(SourceCategoryScreen())
                            },
                        )
                    },
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.sourcesTabCategoriesFilter(),
                        title = stringResource(SYMR.strings.pref_source_source_filtering),
                        subtitle = stringResource(SYMR.strings.pref_source_source_filtering_summery),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.useNewSourceNavigation(),
                        title = stringResource(SYMR.strings.pref_source_navigation),
                        subtitle = stringResource(SYMR.strings.pref_source_navigation_summery),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.allowLocalSourceHiddenFolders(),
                        title = stringResource(SYMR.strings.pref_local_source_hidden_folders),
                        subtitle = stringResource(SYMR.strings.pref_local_source_hidden_folders_summery),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(SYMR.strings.feed),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.hideFeedTab(),
                        title = stringResource(SYMR.strings.pref_hide_feed),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = uiPreferences.feedTabInFront(),
                        title = stringResource(SYMR.strings.pref_feed_position),
                        subtitle = stringResource(SYMR.strings.pref_feed_position_summery),
                        enabled = hideFeedTab.not(),
                    ),
                    // KMK -->
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.hideInLibraryFeedItems(),
                        title = stringResource(MR.strings.pref_hide_in_library_items),
                    ),
                    // KMK <--
                ),
            ),
            // SY <--
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_sources),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.hideInLibraryItems(),
                        title = stringResource(MR.strings.pref_hide_in_library_items),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.extensionStores),
                        subtitle = pluralStringResource(MR.plurals.num_repos, reposCount.toInt(), reposCount),
                        onClick = {
                            navigator.push(ExtensionStoresScreen())
                        },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_category_nsfw_content),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.SwitchPreference(
                        preference = sourcePreferences.showNsfwSource(),
                        title = stringResource(MR.strings.pref_show_nsfw_source),
                        subtitle = stringResource(MR.strings.requires_app_restart),
                        onValueChanged = {
                            (context as FragmentActivity).authenticate(
                                title = context.stringResource(MR.strings.pref_category_nsfw_content),
                            )
                        },
                    ),
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.parental_controls_info)),
                ),
            ),
        )
    }
}
