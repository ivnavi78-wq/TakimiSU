package eu.kanade.presentation.more.settings.screen

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ChromeReaderMode
import androidx.compose.material.icons.outlined.CollectionsBookmark
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.ContentPaste
import androidx.compose.material.icons.outlined.DateRange
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.rememberRadarHealthNow
import eu.kanade.presentation.more.settings.LocalPreferenceHighlighted
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.PreferenceScreen
import eu.kanade.presentation.more.settings.SettingsSectionNavigation
import eu.kanade.presentation.more.settings.widget.SettingsNavigationTile
import eu.kanade.presentation.more.settings.widget.SettingsSectionTitle
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.more.settings.widget.highlightBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import eu.kanade.tachiyomi.data.backup.writeNewDocument
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.data.download.TakimiDownloadCleaner
import eu.kanade.tachiyomi.data.library.LibraryFetchBudget
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.ui.library.FrozenReview
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiLibraryDuplicatesDialog
import eu.kanade.tachiyomi.ui.library.TakimiMarathonDialog
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.library.TakimiReleaseCalendarScreen
import eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import eu.kanade.tachiyomi.ui.manga.SourceHealthEntry
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiBackupAdapters
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.ScanGpuPreset
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import eu.kanade.tachiyomi.ui.reader.TakimiTextCruiseControl
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toPersistentMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import okio.source
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.LogPrivacy
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import tachiyomi.core.common.i18n.stringResource as contextString
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState

object TakimiBootstrap {
    @Volatile
    private var initialized = false

    fun init(context: Context) {
        if (initialized) return
        initialized = true
        val prefStore = Injekt.get<PreferenceStore>()
        fun safeInit(name: String, block: () -> Unit) {
            runCatching(block).onFailure {
                // KMK -->
                android.util.Log.e("TakimiBootstrap", "Init failed: $name [${LogPrivacy.failure(it)}]")
                // KMK <--
            }
        }
        safeInit("SourceRadar") { SourceRadar.initCacheDir(context, prefStore) }
        safeInit("RadarSourceHealth") { RadarSourceHealth.init(context) }
        safeInit("ChapterBridge") { TakimiChapterBridgeStore.init(context) }
        safeInit("ScanlatorPin") { TakimiScanlatorPinStore.init(context) }
        safeInit("LibraryAudit") { TakimiLibraryAudit.init(context) }
        safeInit("CategoryRules") { TakimiCategoryRuleEngine.init(context) }
        safeInit("SmartAhead") { SmartAheadDownloadPlanner.init(context) }
        safeInit("PageBookmarks") { TakimiPageBookmarkStore.init(context) }
        safeInit("BannerFilter") { TakimiBannerFilterStore.init(context) }
        safeInit("Metadata") { TakimiMetadataStore.ensureLoaded(prefStore) }
        safeInit("MangaNotes") { MangaNotesStore.ensureLoaded(prefStore) }
        safeInit("ScanEnhancer") { TakimiScanEnhancer.ensureLoaded(prefStore) }
        safeInit("TextCruise") { TakimiTextCruiseControl.ensureLoaded(prefStore) }
        safeInit("Marathon") { TakimiMarathonStore.init(context) }
        safeInit("ReleasePredictor") { TakimiReleasePredictor.init(context) }

        TakimiBackupManager.registerPrefKeys(
            booleans = mapOf(
                SourceRadar.AUTO_SCAN_PREF_KEY to true,
                SourceRadar.SAME_LANG_ONLY_PREF_KEY to true,
                SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY to false,
                SourceRadar.NOTIFY_BATCH_PREF_KEY to true,
                SourceRadar.SHOW_BADGE_PREF_KEY to true,
                TakimiMetadataStore.SHOW_PROGRESS_BAR_PREF_KEY to true,
                TakimiMetadataStore.SHOW_RATING_BADGE_PREF_KEY to true,
                TakimiMetadataStore.SHOW_PIN_BADGE_PREF_KEY to true,
                TakimiMetadataStore.SHOW_NOTE_BADGE_PREF_KEY to true,
                TakimiMetadataStore.META_BADGES_COMPACT_PREF_KEY to true,
                TakimiMetadataStore.META_BADGES_END_PREF_KEY to true,
                TakimiReaderSession.SHOW_ETA_PREF_KEY to true,
                TakimiReaderSession.NIGHT_ENABLED_PREF_KEY to false,
                TakimiReaderSession.NIGHT_WARM_PREF_KEY to true,
                TakimiReaderSession.FORCE_HIGH_HZ_PREF_KEY to true,
                TakimiReaderSession.COMPACT_TRANSITION_PREF_KEY to true,
                TakimiReaderSession.VOL_KEYS_SPEED_PREF_KEY to true,
                TakimiReaderSession.AUTOFADE_BAR_PREF_KEY to true,
                TakimiReaderSession.SOFT_CHAPTER_STOP_PREF_KEY to false,
                TakimiReaderSession.SHOW_FPS_HUD_PREF_KEY to false,
                TakimiReaderSession.PRELOAD_NEXT_CHAPTER_PREF_KEY to true,
                TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY to true,
                TakimiScanEnhancer.GAP_TRIM_PREF_KEY to false,
                TakimiScanEnhancer.SEAM_TRIM_PREF_KEY to false,
                TakimiScanEnhancer.SMART_AMOLED_BW_PREF_KEY to false,
                TakimiScanEnhancer.SHARPEN_PREF_KEY to false,
                TakimiScanEnhancer.CHAPTER_PROGRESS_BAR_PREF_KEY to false,
                TakimiCategoryRuleEngine.SILENT_ADD_ENABLED_PREF_KEY to true,
                TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY to false,
                TakimiLibraryAudit.SKIP_PINNED_PREF_KEY to true,
                TakimiScanlatorPinStore.AUTO_PIN_ENABLED_PREF_KEY to true,
                TakimiScanlatorPinStore.SKIP_DUPE_BY_PIN_PREF_KEY to true,
                TakimiBannerFilterStore.ENABLED_PREF_KEY to true,
                SmartAheadDownloadPlanner.ENABLED_PREF_KEY to false,
                SmartAheadDownloadPlanner.WIFI_ONLY_PREF_KEY to true,
                SmartAheadDownloadPlanner.CLEANUP_READ_PREF_KEY to true,
                TakimiUpdateAccelerator.CIRCUIT_BREAKER_ENABLED_KEY to true,
                TakimiTextCruiseControl.ENABLED_PREF_KEY to false,
                TakimiBackupManager.SMART_SHELVES_ENABLED_PREF_KEY to true,
                TakimiMarathonStore.AUTO_NEXT_ENABLED_PREF_KEY to true,
                TakimiUpdateAccelerator.SMART_WINDOW_ENABLED_KEY to false,
                "takimisu_browse_quick_peek_v1" to true,
            ),
            ints = mapOf(
                SourceRadar.MAX_SOURCES_PREF_KEY to 12,
                TakimiReaderSession.NIGHT_START_HOUR_PREF_KEY to 23,
                TakimiReaderSession.NIGHT_END_HOUR_PREF_KEY to 7,
                TakimiReaderSession.AUTO_RETRY_COUNT_PREF_KEY to 2,
                TakimiDownloadCleaner.CLEANUP_DAYS_PREF_KEY to 0,
                TakimiUpdateAccelerator.CONCURRENT_SOURCES_KEY to 8,
                // KMK --> Export an unset choice as the actual adaptive default, not a fixed worker count.
                TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY to TakimiUpdateAccelerator.ADAPTIVE_SOURCE_CONCURRENCY,
                // KMK <--
                TakimiUpdateAccelerator.MANGA_TIMEOUT_SEC_KEY to LibraryFetchBudget.AUTO,
                TakimiUpdateAccelerator.CIRCUIT_BREAKER_THRESHOLD_KEY to 3,
                TakimiTextCruiseControl.STRENGTH_PREF_KEY to 1,
                TakimiDownloadCleaner.KEEP_LAST_PREF_KEY to 2,
                TakimiLibraryAudit.STALE_DAYS_PREF_KEY to 90,
                SmartAheadDownloadPlanner.AHEAD_COUNT_PREF_KEY to 2,
                SmartAheadDownloadPlanner.ACTIVE_WINDOW_DAYS_PREF_KEY to 5,
                SmartAheadDownloadPlanner.MIN_BATTERY_PREF_KEY to 30,
            ),
            floats = mapOf(
                TakimiReaderSession.AUTOSCROLL_SPEED_PREF_KEY to 1.8f,
                TakimiReaderSession.NIGHT_ALPHA_PREF_KEY to 0.25f,
                TakimiReaderSession.SPEED_SLOT_1_PREF_KEY to 1.0f,
                TakimiReaderSession.SPEED_SLOT_2_PREF_KEY to 1.8f,
                TakimiReaderSession.SPEED_SLOT_3_PREF_KEY to 3.2f,
                TakimiScanEnhancer.MANUAL_CONTRAST_PREF_KEY to 1.0f,
                TakimiScanEnhancer.MANUAL_SATURATION_PREF_KEY to 1.0f,
                TakimiScanEnhancer.MANUAL_WARMTH_PREF_KEY to 0.0f,
            ),
            strings = mapOf(
                SourceRadar.PRIORITY_SOURCES_PREF_KEY to "",
                SourceRadar.SMART_SHELVES_BACKUP_KEY to "",
                TakimiBackupManager.SMART_SHELVES_JSON_PREF_KEY to "",
                TakimiScanEnhancer.DEFAULT_PRESET_PREF_KEY to ScanGpuPreset.OFF.code,
            ),
            stringSets = mapOf(
                SourceRadar.IGNORED_MANGA_PREF_KEY to emptySet(),
                SourceRadar.IGNORED_SOURCES_PREF_KEY to emptySet(),
                SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY to emptySet(),
            ),
        )

        TakimiBackupManager.adapters = TakimiBackupAdapters(
            exportNotes = { MangaNotesStore.exportMapStrict(it) },
            importNotes = { map, store -> MangaNotesStore.importMapChecked(map, store) },
            exportPinnedIds = { TakimiMetadataStore.exportPinnedStrict(it) },
            importPinnedIds = { ids, store -> TakimiMetadataStore.importPinnedChecked(ids, store) },
            exportRatings = { TakimiMetadataStore.exportRatingsStrict(it) },
            importRatings = { map, store -> TakimiMetadataStore.importRatingsChecked(map, store) },
            exportRadarQueries = { TakimiMetadataStore.exportRadarQueriesStrict(it) },
            importRadarQueries = { map, store -> TakimiMetadataStore.importRadarQueriesChecked(map, store) },
            exportScanPresets = { TakimiScanEnhancer.exportPresetsStrict(it) },
            importScanPresets = { map, store -> TakimiScanEnhancer.importPresetsChecked(map, store) },
            exportAutoScrollSpeeds = { TakimiScanEnhancer.exportSpeedsStrict(it) },
            importAutoScrollSpeeds = { map, store -> TakimiScanEnhancer.importSpeedsChecked(map, store) },
            importLegacyV1 = { raw, store -> SourceRadar.importTakimiSuConfig(raw, store) },
        )
    }
}

@Composable
private fun Screen.TakimiPrefScaffold(
    title: String,
    onBack: () -> Unit,
    items: List<Preference>,
    subtitle: String? = null,
    bottomBar: @Composable () -> Unit = {},
) {
    val state = rememberLazyListState()
    Scaffold(
        bottomBar = bottomBar,
        topBar = { scrollBehavior ->
            AppBar(
                title = title,
                subtitle = subtitle,
                navigateUp = onBack,
                actions = { SettingsSectionNavigation(items, state) },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        PreferenceScreen(
            searchTarget = remember { SearchableSettings.pendingSearchTarget?.takeIf { it.routeKey == key } },
            items = items,
            state = state,
            contentPadding = contentPadding,
        )
    }
}

@Composable
private fun activeRadarCooldowns(entries: Map<Long, SourceHealthEntry>): List<SourceHealthEntry> {
    val now = rememberRadarHealthNow(entries)
    return remember(entries, now) {
        entries.values.filter { it.isInCooldown(now) }.sortedByDescending { it.cooldownUntilMillis }
    }
}

// KMK -->
internal enum class TakimiHubDialog(val label: String) {
    MARATHON("Марафон"),
    RECOVERY("Восстановление миграций и мостов"),
    ;

    @Composable
    fun Content(onDismiss: () -> Unit) {
        when (this) {
            MARATHON -> TakimiMarathonDialog(onDismissRequest = onDismiss)
            RECOVERY -> MigrationRecoveryDialog(onDismiss = onDismiss)
        }
    }
}
// KMK <--

object SettingsTakimiScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val prefStore = remember { Injekt.get<PreferenceStore>() }
        val cacheRev by SourceRadar.cacheRevision.collectAsState()
        val healthEntries by RadarSourceHealth.entries.collectAsState()
        val (cachedTotal, cachedAhead) = remember(cacheRev) { SourceRadar.getCacheStats(prefStore) }
        val activeCooldowns = activeRadarCooldowns(healthEntries).size
        val marathonQueue by TakimiMarathonStore.queue.collectAsState()
        // KMK -->
        var activeDialog by rememberSaveable { mutableStateOf<TakimiHubDialog?>(null) }
        activeDialog?.Content { activeDialog = null }
        // KMK <--

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = "TakimiSU",
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                )
            },
        ) { contentPadding ->
            LazyColumn(contentPadding = contentPadding) {
                item(key = "version") {
                    Text(
                        text = "TakimiSU ${BuildConfig.VERSION_NAME} · ${BuildConfig.VERSION_CODE}",
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                item(key = "radar") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                        shape = MaterialTheme.shapes.extraLarge,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text("Радар и источники", style = MaterialTheme.typography.titleLarge)
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                if (maxWidth.value >= 240f * LocalDensity.current.fontScale) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                        TakimiHubMetric("$cachedAhead", "С опережением", Modifier.weight(1f))
                                        TakimiHubMetric("$cachedTotal", "Записей кэша", Modifier.weight(1f))
                                    }
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        TakimiHubMetric("$cachedAhead", "С опережением", Modifier.fillMaxWidth())
                                        TakimiHubMetric("$cachedTotal", "Записей кэша", Modifier.fillMaxWidth())
                                    }
                                }
                            }
                            Text(
                                text = "Локальная пауза Радара: $activeCooldowns источников",
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (activeCooldowns > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(
                                modifier = Modifier.fillMaxWidth(),
                                onClick = { navigator.push(SettingsTakimiRadarScreen) },
                            ) { Text("Открыть Радар и его настройки") }
                        }
                    }
                }
                item(key = "reading_heading") { SettingsSectionTitle("Чтение и релизы") }
                item(key = "marathon") {
                    SettingsNavigationTile(
                        last = false,
                        title = TakimiHubDialog.MARATHON.label,
                        subtitle = "В очереди: ${marathonQueue.size} · автопереход и подборка «На вечер»",
                        icon = Icons.Outlined.PlayArrow,
                        onClick = { activeDialog = TakimiHubDialog.MARATHON },
                    )
                }
                item(key = "calendar") {
                    SettingsNavigationTile(
                        first = false,
                        last = false,
                        title = "Календарь релизов",
                        subtitle = "График онгоингов, пропавшие тайтлы и умное окно обновлений",
                        icon = Icons.Outlined.DateRange,
                        onClick = { navigator.push(TakimiReleaseCalendarScreen) },
                    )
                }
                item(key = "reader") {
                    SettingsNavigationTile(
                        first = false,
                        title = "Читалка и обработка сканов",
                        subtitle = "Частота кадров, пресеты, автоскролл и переходы между главами",
                        icon = Icons.AutoMirrored.Outlined.ChromeReaderMode,
                        onClick = { navigator.push(SettingsTakimiReaderScreen) },
                    )
                }
                item(key = "automation_heading") { SettingsSectionTitle("Автоматизация библиотеки") }
                item(key = "library") {
                    SettingsNavigationTile(
                        last = false,
                        title = "Библиотека и автоправила",
                        subtitle = "Полки, заморозка, дубли, аудит и бейджи обложек",
                        icon = Icons.Outlined.CollectionsBookmark,
                        onClick = { navigator.push(SettingsTakimiLibraryScreen) },
                    )
                }
                item(key = "network") {
                    SettingsNavigationTile(
                        first = false,
                        title = "Сеть, предзагрузка и очистка",
                        subtitle = "Повтор запросов, ограничения скорости и автоматическая очистка",
                        icon = Icons.Outlined.Sync,
                        onClick = { navigator.push(SettingsTakimiNetworkScreen) },
                    )
                }
                item(key = "maintenance_heading") { SettingsSectionTitle("Данные и обслуживание") }
                item(key = "diagnostics") {
                    SettingsNavigationTile(
                        last = false,
                        title = "Диагностика и замеры",
                        subtitle = "Скорость обновления, память, проверки и экспорт отчёта",
                        icon = Icons.Outlined.QueryStats,
                        onClick = { navigator.push(SettingsTakimiDiagnosticsScreen) },
                    )
                }
                item(key = "backup") {
                    SettingsNavigationTile(
                        first = false,
                        last = false,
                        title = TakimiSettingsGroup.BACKUP_SCREEN_TITLE,
                        subtitle = "Дополнительные настройки и данные (.json), без библиотеки",
                        icon = Icons.Outlined.Storage,
                        onClick = { navigator.push(SettingsTakimiBackupScreen) },
                    )
                }
                item(key = "recovery") {
                    SettingsNavigationTile(
                        first = false,
                        title = TakimiHubDialog.RECOVERY.label,
                        subtitle = "Проверка локального журнала и безопасный повтор восстановления",
                        icon = Icons.Outlined.Sync,
                        onClick = { activeDialog = TakimiHubDialog.RECOVERY },
                    )
                }
            }
        }
    }
}

@Composable
private fun TakimiHubMetric(value: String, label: String, modifier: Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(value, style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun MigrationRecoveryDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var journal by remember { mutableStateOf(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus()) }
    var bridgeAvailable by remember { mutableStateOf(TakimiChapterBridgeStore.isStorageAvailable()) }
    var bookmarksAvailable by remember { mutableStateOf(TakimiPageBookmarkStore.isStorageAvailable()) }
    var busy by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
        title = { Text("Восстановление миграций") },
        text = {
            // KMK -->
            Column(
                modifier = Modifier.heightIn(max = 360.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(if (journal.available) "Незавершённых операций: ${journal.pendingCount}" else "Журнал недоступен")
                Text(if (bridgeAvailable) "Хранилище мостов доступно" else "Хранилище мостов недоступно")
                Text(if (bookmarksAvailable) "Закладки страниц доступны" else "Хранилище закладок недоступно")
                Text("Повторная проверка использует только локальные данные. Не удаляет журнал, загрузки или повреждённые файлы.")
                if (busy) Text("Проверка…")
                if (failure || !journal.available || !bridgeAvailable || !bookmarksAvailable || (journal.pendingCount ?: 0) > 0) {
                    Text(
                        "Если проблема остаётся, сохраните текущие данные. Не очищайте хранилище приложения.",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            // KMK <--
        },
        confirmButton = {
            TextButton(
                enabled = !busy,
                onClick = {
                    busy = true
                    failure = false
                    scope.launch {
                        try {
                            withIOContext {
                                Injekt.get<mihon.domain.migration.usecases.MigrateMangaUseCase>()
                                    .retryInterruptedMigrations(context.applicationContext)
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failure = true
                        } finally {
                            journal = mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus()
                            bridgeAvailable = TakimiChapterBridgeStore.isStorageAvailable()
                            bookmarksAvailable = TakimiPageBookmarkStore.isStorageAvailable()
                            busy = false
                        }
                    }
                },
            ) { Text("Повторить проверку") }
        },
        dismissButton = {
            TextButton(enabled = !busy, onClick = onDismiss) { Text("Закрыть") }
        },
    )
}

object SettingsTakimiRadarScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiRadarScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val prefStore = remember { Injekt.get<PreferenceStore>() }
        val context = LocalContext.current

        val radarAutoScanPref = remember { prefStore.getBoolean(SourceRadar.AUTO_SCAN_PREF_KEY, true) }
        val radarSameLangPref = remember { prefStore.getBoolean(SourceRadar.SAME_LANG_ONLY_PREF_KEY, true) }
        val radarAutoAfterUpdatePref = remember { prefStore.getBoolean(SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY, false) }
        val radarNotifyBatchPref = remember { prefStore.getBoolean(SourceRadar.NOTIFY_BATCH_PREF_KEY, true) }
        val radarMaxSourcesPref = remember { prefStore.getInt(SourceRadar.MAX_SOURCES_PREF_KEY, 12) }
        val radarIgnoredPref = remember { prefStore.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet()) }
        val radarIgnoredSourcesPref = remember { prefStore.getStringSet(SourceRadar.IGNORED_SOURCES_PREF_KEY, emptySet()) }
        val prioritySourcesPref = remember { prefStore.getString(SourceRadar.PRIORITY_SOURCES_PREF_KEY, "") }
        val batchCatIdsPref = remember { prefStore.getStringSet(SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY, emptySet()) }

        val radarIgnoredSet by radarIgnoredPref.collectPrefAsState()
        val radarIgnoredSourcesSet by radarIgnoredSourcesPref.collectPrefAsState()
        val prioritySourcesVal by prioritySourcesPref.collectPrefAsState()
        val batchCatIds by batchCatIdsPref.collectPrefAsState()
        val radarBatchState by SourceRadar.batchState.collectAsState()
        val cacheRev by SourceRadar.cacheRevision.collectAsState()
        val healthEntries by RadarSourceHealth.entries.collectAsState()

        // KMK -->
        val radarScope = rememberCoroutineScope()
        val exclusionFailure = stringResource(KMR.strings.takimi_radar_exclusion_failed)
        val cacheFailure = stringResource(KMR.strings.takimi_radar_cache_clear_failed)
        fun clearExclusions(change: () -> Boolean) {
            radarScope.launch {
                if (!withIOContext { change() }) context.toast(exclusionFailure)
            }
        }
        // KMK <--
        val (cachedTotal, cachedAhead) = remember(cacheRev) { SourceRadar.getCacheStats(prefStore) }
        val activeCooldowns = activeRadarCooldowns(healthEntries)

        // KMK -->
        var showPriorityDialog by rememberSaveable { mutableStateOf(false) }
        var showCategoryDialog by rememberSaveable { mutableStateOf(false) }
        // KMK <--
        var allCategories by remember { mutableStateOf<List<Category>>(emptyList()) }

        LaunchedEffect(showCategoryDialog) {
            if (showCategoryDialog) {
                allCategories = runCatching { Injekt.get<GetCategories>().await() }
                    .getOrDefault(emptyList())
                    .filterNot(Category::isSystemCategory)
            }
        }

        var showPauses by rememberSaveable { mutableStateOf(false) }
        if (showPauses) {
            AlertDialog(
                onDismissRequest = { showPauses = false },
                title = { Text(stringResource(KMR.strings.takimi_radar_pauses)) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (activeCooldowns.isEmpty()) Text(stringResource(KMR.strings.takimi_radar_no_pauses))
                        activeCooldowns.forEach { Text("${it.sourceName} · ${it.remainingMinutes()} мин · ${it.lastReason}") }
                    }
                },
                confirmButton = { TextButton(onClick = { showPauses = false }) { Text(stringResource(MR.strings.action_close)) } },
            )
        }

        if (showPriorityDialog) {
            // KMK --> Keep an open draft independent of later preference emissions.
            var draft by rememberSaveable { mutableStateOf(prioritySourcesVal) }
            // KMK <--
            AlertDialog(
                onDismissRequest = { showPriorityDialog = false },
                title = { Text("Приоритетные источники Радара") },
                text = {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        label = { Text("Через запятую (например: MangaLib, Senkuro)") },
                        singleLine = false,
                        maxLines = 4,
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            // KMK -->
                            if (draft.trim() != prioritySourcesPref.get()) SourceRadar.searchSettingsChanged()
                            // KMK <--
                            prioritySourcesPref.set(draft.trim())
                            showPriorityDialog = false
                        },
                    ) { Text("Сохранить") }
                },
                dismissButton = {
                    TextButton(onClick = { showPriorityDialog = false }) { Text("Отмена") }
                },
            )
        }

        if (showCategoryDialog) {
            // KMK --> Save category identifiers, including those not loaded into the visible list yet.
            var selected by rememberSaveable(
                stateSaver = listSaver<Set<String>, String>(save = { it.toList() }, restore = { it.toSet() }),
            ) { mutableStateOf(batchCatIds) }
            // KMK <--
            AlertDialog(
                onDismissRequest = { showCategoryDialog = false },
                title = { Text("Категории для пакетного Радара") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = "Если ничего не выбрано — проверяется вся библиотека.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(bottom = 8.dp),
                        )
                        val options = listOf("0" to "По умолчанию") + allCategories.map { it.id.toString() to it.name }
                        options.forEach { (idStr, name) ->
                            // KMK --> One accessible checkbox target for the complete category row.
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .toggleable(
                                        value = idStr in selected,
                                        role = Role.Checkbox,
                                        onValueChange = { checked ->
                                            selected = if (checked) selected + idStr else selected - idStr
                                        },
                                    )
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = idStr in selected,
                                    onCheckedChange = null,
                                )
                                Text(text = name, modifier = Modifier.weight(1f).padding(start = 8.dp))
                            }
                            // KMK <--
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            batchCatIdsPref.set(selected)
                            showCategoryDialog = false
                        },
                    ) { Text("Применить") }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            batchCatIdsPref.set(emptySet())
                            showCategoryDialog = false
                        },
                    ) { Text("Все категории") }
                },
            )
        }

        TakimiPrefScaffold(
            title = "Радар и источники",
            onBack = navigator::pop,
            bottomBar = {
                Button(
                    onClick = { if (radarBatchState.isRunning) SourceRadar.stopBatchScan() else SourceRadar.startBatchScan() },
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                ) { Text(if (radarBatchState.isRunning) stringResource(KMR.strings.takimi_radar_stop) else stringResource(KMR.strings.takimi_radar_start)) }
            },
            items = listOf(
                Preference.PreferenceItem.CustomPreference(title = stringResource(KMR.strings.takimi_radar_title)) {
                    RadarFindingsPreview()
                },
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.RADAR_SCAN,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.CustomPreference(title = stringResource(KMR.strings.takimi_radar_status)) {
                            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                if (activeCooldowns.isNotEmpty()) {
                                    TextButton(onClick = { showPauses = true }) {
                                        Text(stringResource(KMR.strings.takimi_radar_pause_count, activeCooldowns.size))
                                    }
                                }
                                if (radarBatchState.total > 0) {
                                    Text(stringResource(KMR.strings.takimi_radar_processed, radarBatchState.processed, radarBatchState.total, radarBatchState.foundAhead))
                                    if (radarBatchState.isRunning) {
                                        LinearProgressIndicator(
                                            progress = { (radarBatchState.processed.toFloat() / radarBatchState.total).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth(),
                                        )
                                    }
                                } else if (radarBatchState.isRunning) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                } else {
                                    Text(stringResource(KMR.strings.takimi_radar_scope), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        },
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_CATEGORY_FILTER.title,
                            subtitle = if (batchCatIds.isEmpty()) "Вся библиотека" else "Выбрано категорий: ${batchCatIds.size}",
                            onClick = { showCategoryDialog = true },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_PRIORITY.title,
                            subtitle = prioritySourcesVal.ifBlank { "Не заданы" },
                            onClick = { showPriorityDialog = true },
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = radarMaxSourcesPref,
                            entries = persistentMapOf(
                                4 to "4 источника (быстро)",
                                8 to "8 источников",
                                12 to "12 источников (по умолчанию)",
                                20 to "20 источников (глубокий поиск)",
                            ),
                            title = TakimiSetting.RADAR_SOURCE_LIMIT.title,
                            // KMK -->
                            onValueChanged = {
                                SourceRadar.searchSettingsChanged()
                                true
                            },
                            // KMK <--
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = radarSameLangPref,
                            title = TakimiSetting.RADAR_SAME_LANGUAGE.title,
                            // KMK -->
                            onValueChanged = {
                                SourceRadar.searchSettingsChanged()
                                true
                            },
                            // KMK <--
                            subtitle = "Не тратить запросы на каталоги других языков",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = radarAutoScanPref,
                            title = TakimiSetting.RADAR_AUTO_CARD.title,
                            // KMK -->
                            onValueChanged = {
                                SourceRadar.searchSettingsChanged()
                                true
                            },
                            // KMK <--
                            subtitle = "Искать новые главы на других источниках при 0–1 непрочитанной",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = radarAutoAfterUpdatePref,
                            title = TakimiSetting.RADAR_AFTER_UPDATE.title,
                            subtitle = "Запускать фоновый Радар по завершении глобального обновления",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = radarNotifyBatchPref,
                            title = TakimiSetting.RADAR_NOTIFY.title,
                            subtitle = "Показывать системное уведомление о найденных опережениях",
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.RADAR_CACHE,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_COOLDOWN.title,
                            subtitle = if (activeCooldowns.isEmpty()) {
                                "Нет активных локальных пауз Радара"
                            } else {
                                "${activeCooldowns.size} источников на локальной паузе\n" +
                                    activeCooldowns.take(3).joinToString("\n") { "${it.sourceName}: ${it.lastReason} (${it.remainingMinutes()}м)" } +
                                    "\nСброс не отменяет серверные ограничения"
                            },
                            onClick = {
                                RadarSourceHealth.clearAll()
                                context.toast("Локальная пауза Radar сброшена; серверные ограничения сохраняются")
                            },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_CLEAR_CACHE.title,
                            subtitle = "Записей: $cachedTotal, с опережением: $cachedAhead",
                            onClick = {
                                // KMK -->
                                radarScope.launch {
                                    val cleared = withIOContext { SourceRadar.clearCache(prefStore) }
                                    context.toast(if (cleared) "Кэш Радара очищен" else cacheFailure)
                                }
                                // KMK <--
                            },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_CLEAR_IGNORED_TITLES.title,
                            subtitle = "Исключено тайтлов: ${radarIgnoredSet.size}",
                            // KMK -->
                            onClick = { clearExclusions { SourceRadar.clearIgnored(prefStore) } },
                            // KMK <--
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.RADAR_CLEAR_IGNORED_SOURCES.title,
                            subtitle = "Исключено источников: ${radarIgnoredSourcesSet.size}",
                            // KMK -->
                            onClick = { clearExclusions { SourceRadar.clearIgnoredSources(prefStore) } },
                            // KMK <--
                        ),
                    ),
                ),
            ),
        )
    }
}

// KMK -->
@Composable
internal fun FrozenReviewDialog(
    onChooseFile: (() -> Unit)? = null,
    allowPartialBackup: Boolean = false,
    onClose: () -> Unit,
) {
    var review by remember { mutableStateOf<FrozenReview?>(null) }
    var chosen by remember { mutableStateOf(emptySet<Long>()) }
    var confirming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(Unit) {
        try {
            review = TakimiV21Coordinator.frozenCandidates()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val snapshot = review
    val entries = snapshot?.entries.orEmpty()
    val groups = remember(entries) {
        entries.groupBy { it.canDiscard }
            .mapValues { (_, rows) -> rows.map { it.record.mangaId }.toSet() }
    }
    val reviewList = rememberLazyListState()
    val confirmationList = rememberLazyListState()
    LaunchedEffect(confirming) {
        if (confirming) confirmationList.scrollToItem(0)
    }
    val selected = entries.filter { it.record.mangaId in chosen }
    val discarded = selected.count { it.canDiscard }
    val unavailable = snapshot?.unavailable ?: 0
    val continueAfterReview = onChooseFile != null && snapshot?.coversOmissions(chosen) == true
    fun dismiss() {
        if (saving) return
        if (confirming && !failed) confirming = false else onClose()
    }
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text(stringResource(KMR.strings.takimi_freeze_review)) },
        text = {
            when {
                failed -> Text(stringResource(KMR.strings.takimi_freeze_review_failed))
                snapshot == null -> androidx.compose.material3.CircularProgressIndicator()
                else -> LazyColumn(
                    modifier = Modifier.heightIn(max = 400.dp),
                    state = if (confirming) confirmationList else reviewList,
                ) {
                    if (confirming) {
                        item {
                            Text(stringResource(KMR.strings.takimi_freeze_review_summary, selected.size - discarded, discarded))
                        }
                    } else {
                        if (snapshot.omitted > 0) {
                            item {
                                Text(
                                    when {
                                        snapshot.missingOwner -> stringResource(KMR.strings.takimi_freeze_owner_missing)
                                        onChooseFile != null && !allowPartialBackup -> stringResource(KMR.strings.takimi_freeze_settings_only)
                                        else -> stringResource(KMR.strings.takimi_freeze_before_backup, snapshot.omitted)
                                    },
                                )
                            }
                        }
                        if (unavailable > 0) {
                            item { Text(stringResource(KMR.strings.takimi_freeze_review_unavailable, unavailable)) }
                        } else if (entries.isEmpty()) {
                            item { Text(stringResource(KMR.strings.takimi_freeze_no_candidates)) }
                        }
                    }
                    if (!confirming) {
                        for (discard in listOf(false, true)) {
                            val ids = groups[discard] ?: continue
                            if (ids.size < 2) continue
                            item(key = "select_$discard") {
                                val checked = chosen.containsAll(ids)
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .toggleable(checked, role = Role.Checkbox) {
                                            chosen = if (it) chosen + ids else chosen - ids
                                        },
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                                    val label = if (discard) KMR.strings.takimi_freeze_select_stale else KMR.strings.takimi_freeze_select_links
                                    Text(
                                        stringResource(label, ids.size),
                                        color = if (discard) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.labelLarge,
                                    )
                                }
                            }
                        }
                    }
                    val rows = if (confirming) selected else entries
                    items(rows.size, key = { rows[it].record.mangaId }) { index ->
                        val entry = rows[index]
                        val id = entry.record.mangaId
                        val checked = id in chosen
                        val toggle = if (confirming) {
                            Modifier
                        } else {
                            Modifier.toggleable(checked, role = Role.Checkbox) {
                                chosen = if (it) chosen + id else chosen - id
                            }
                        }
                        Row(
                            Modifier.fillMaxWidth().then(toggle).heightIn(min = 48.dp).padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (!confirming) Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                            Column {
                                Text(entry.title, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    stringResource(
                                        when {
                                            !entry.favorite -> KMR.strings.takimi_freeze_review_removed
                                            entry.canDiscard && entry.record.frozenCategoryId in entry.shelves -> KMR.strings.takimi_freeze_review_extra
                                            entry.canDiscard -> KMR.strings.takimi_freeze_review_moved
                                            else -> KMR.strings.takimi_freeze_link
                                        },
                                    ),
                                    color = if (entry.canDiscard) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (confirming) Text(entry.url, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (selected.isNotEmpty() && !failed) {
                TextButton(enabled = !saving, onClick = {
                    if (!confirming) {
                        confirming = true
                        return@TextButton
                    }
                    saving = true
                    scope.launch {
                        try {
                            if (TakimiV21Coordinator.confirmFrozenReview(selected)) {
                                if (continueAfterReview) {
                                    onChooseFile?.invoke()
                                } else {
                                    val remaining = TakimiV21Coordinator.frozenCandidates()
                                    review = remaining
                                    chosen = emptySet()
                                    confirming = false
                                    if (remaining.entries.isEmpty() && remaining.unavailable == 0) onClose()
                                }
                            } else {
                                failed = true
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                }) {
                    Text(
                        when {
                            confirming && continueAfterReview -> stringResource(KMR.strings.takimi_freeze_apply_backup)
                            confirming -> stringResource(KMR.strings.takimi_freeze_review_apply)
                            else -> stringResource(KMR.strings.takimi_freeze_review_selected, selected.size)
                        },
                    )
                }
            } else if (onChooseFile != null && !failed && snapshot != null && !snapshot.missingOwner &&
                (snapshot.omitted == 0 || allowPartialBackup)
            ) {
                TextButton(enabled = !saving, onClick = onChooseFile) {
                    Text(
                        stringResource(
                            if (snapshot.omitted == 0) KMR.strings.backup_choose_destination else KMR.strings.takimi_freeze_skip_backup,
                        ),
                    )
                }
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = ::dismiss) {
                Text(stringResource(if (confirming && !failed) MR.strings.action_cancel else MR.strings.action_close))
            }
        },
    )
}
// KMK <--

object SettingsTakimiLibraryScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiLibraryScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val prefStore = remember { Injekt.get<PreferenceStore>() }
        val frozenMap by TakimiLibraryAudit.frozenByMangaId.collectAsState()
        // KMK -->
        var reviewFrozen by rememberSaveable { mutableStateOf(false) }
        if (reviewFrozen) FrozenReviewDialog { reviewFrozen = false }
        // KMK <--
        val exemptSet by TakimiLibraryAudit.exemptIds.collectAsState()
        val rulesMap by TakimiCategoryRuleEngine.rulesByCategoryId.collectAsState()
        val lockedSet by TakimiCategoryRuleEngine.manualLockedIds.collectAsState()
        var showDuplicatesDialog by rememberSaveable { mutableStateOf(false) }

        if (showDuplicatesDialog) {
            TakimiLibraryDuplicatesDialog(
                onDismiss = {
                    showDuplicatesDialog = false
                    TakimiV21Coordinator.clearCachedDuplicates()
                },
            )
        }

        TakimiPrefScaffold(
            title = "Библиотека, правила и аудит",
            onBack = navigator::pop,
            items = listOf(
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.LIBRARY_UPDATE,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(TakimiUpdateAccelerator.CONCURRENT_SOURCES_KEY, 8),
                            entries = persistentMapOf(
                                5 to "5 источников (стандарт)",
                                8 to "8 источников (быстро)",
                                10 to "10 источников (турбо)",
                                12 to "12 источников (максимум)",
                            ),
                            title = TakimiSetting.LIBRARY_PARALLEL_SOURCES.title,
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(
                                TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY,
                                TakimiUpdateAccelerator.ADAPTIVE_SOURCE_CONCURRENCY,
                            ),
                            entries = persistentMapOf(
                                TakimiUpdateAccelerator.ADAPTIVE_SOURCE_CONCURRENCY to stringResource(KMR.strings.takimi_source_adaptive),
                                1 to "1 поток (бережно)",
                                2 to "2 потока",
                                3 to "3 потока",
                                4 to "4 потока",
                            ),
                            title = TakimiSetting.LIBRARY_SOURCE_THREADS.title,
                            subtitleProvider = { value, entries ->
                                "${entries[value]}\n${stringResource(KMR.strings.takimi_source_limit_explained)}"
                            },
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(TakimiUpdateAccelerator.MANGA_TIMEOUT_SEC_KEY, LibraryFetchBudget.AUTO),
                            entries = persistentMapOf(
                                LibraryFetchBudget.AUTO to stringResource(KMR.strings.takimi_timeout_auto),
                                15 to "15 секунд",
                                20 to "20 секунд",
                                30 to "30 секунд",
                                0 to "Без ограничения",
                            ),
                            title = TakimiSetting.LIBRARY_TITLE_TIMEOUT.title,
                            subtitleProvider = { value, entries ->
                                if (value == LibraryFetchBudget.AUTO) {
                                    stringResource(KMR.strings.takimi_timeout_auto_hint)
                                } else {
                                    entries[value] ?: stringResource(KMR.strings.takimi_timeout_fixed, value)
                                }
                            },
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiUpdateAccelerator.CIRCUIT_BREAKER_ENABLED_KEY, true),
                            title = TakimiSetting.LIBRARY_CIRCUIT_BREAKER.title,
                            subtitle = "После серии сетевых ошибок временно снизить параллельность. При успешных запросах восстановить обычный режим. Серверные ограничения сохраняются.",
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.LIBRARY_RULES,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.LIBRARY_SORT_RULES.title,
                            subtitle = "Активных правил: ${rulesMap.values.count { it.enabled }} (настройка правил — в Настройки → Библиотека → Категории)",
                            onClick = {
                                scope.launch {
                                    val (moved, total) = withIOContext { TakimiV21Coordinator.runBulkCategorySort() }
                                    context.toast("Переложено тайтлов: $moved из $total")
                                }
                            },
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiCategoryRuleEngine.SILENT_ADD_ENABLED_PREF_KEY, true),
                            title = TakimiSetting.LIBRARY_SILENT_RULES.title,
                            subtitle = "Сразу раскладывать новые тайтлы по полкам без диалога выбора категории",
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.LIBRARY_CLEAR_MANUAL_LOCKS.title,
                            subtitle = "Защищено тайтлов: ${lockedSet.size}",
                            onClick = {
                                TakimiCategoryRuleEngine.clearManualLocks()
                                context.toast("Защита ручных переносов сброшена")
                            },
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.LIBRARY_FREEZE,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiLibraryAudit.AUTO_FREEZE_ENABLED_PREF_KEY, false),
                            title = TakimiSetting.LIBRARY_AUTO_FREEZE.title,
                            subtitle = "Проверять онгоинги примерно раз в сутки (с учётом ограничений Android) и возвращать при выходе новой главы",
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(TakimiLibraryAudit.STALE_DAYS_PREF_KEY, 90),
                            entries = persistentMapOf(
                                30 to "30 дней без глав",
                                60 to "60 дней без глав",
                                90 to "90 дней (по умолчанию)",
                                180 to "180 дней без глав",
                            ),
                            title = TakimiSetting.LIBRARY_FREEZE_DAYS.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiLibraryAudit.SKIP_PINNED_PREF_KEY, true),
                            title = TakimiSetting.LIBRARY_FREEZE_SKIP_PINNED.title,
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(KMR.strings.takimi_freeze_review),
                            // KMK -->
                            subtitle = stringResource(KMR.strings.takimi_freeze_review_count, frozenMap.values.count { it.needsIdentityRepair }),
                            // KMK <--
                            enabled = frozenMap.values.any { it.needsIdentityRepair },
                            onClick = { reviewFrozen = true },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.LIBRARY_FREEZE_NOW.title,
                            subtitle = "Сейчас на паузе: ${frozenMap.size}",
                            onClick = {
                                scope.launch {
                                    val (cnt, total) = withIOContext { TakimiV21Coordinator.runAutoFreezeAudit(force = true) }
                                    context.toast("Перенесено на паузу: $cnt из $total")
                                }
                            },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.LIBRARY_FREEZE_CLEAR_EXEMPT.title,
                            subtitle = "Вручную разморожено: ${exemptSet.size}",
                            onClick = {
                                TakimiLibraryAudit.clearExemptions()
                                context.toast("Исключения заморозки сброшены")
                            },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.LIBRARY_DUPLICATES.title,
                            subtitle = "Находит одинаковые тайтлы, добавленные с разных источников",
                            onClick = { showDuplicatesDialog = true },
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.LIBRARY_BADGES,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.SHOW_PROGRESS_BAR_PREF_KEY, true),
                            title = TakimiSetting.BADGE_PROGRESS.title,
                            subtitle = "Тонкая линия показывает процент прочитанных глав",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(SourceRadar.SHOW_BADGE_PREF_KEY, true),
                            title = TakimiSetting.BADGE_RADAR.title,
                            subtitle = "Показывать количество новых глав на другом источнике",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.SHOW_PIN_BADGE_PREF_KEY, true),
                            title = TakimiSetting.BADGE_PIN.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.SHOW_RATING_BADGE_PREF_KEY, true),
                            title = TakimiSetting.BADGE_RATING.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.SHOW_NOTE_BADGE_PREF_KEY, true),
                            title = TakimiSetting.BADGE_NOTE.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.META_BADGES_COMPACT_PREF_KEY, true),
                            title = TakimiSetting.BADGE_COMPACT.title,
                            subtitle = "Убирает «ёлку» из 4–5 отдельных плашек на маленькой обложке",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiMetadataStore.META_BADGES_END_PREF_KEY, true),
                            title = TakimiSetting.BADGE_RIGHT.title,
                            subtitle = "Разделяет счётчик непрочитанных и ваши мета-метки",
                        ),
                    ),
                ),
            ),
        )
    }
}

object SettingsTakimiReaderScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiReaderScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val prefStore = remember { Injekt.get<PreferenceStore>() }
        val defaultPresetPref = remember {
            prefStore.getString(TakimiScanEnhancer.DEFAULT_PRESET_PREF_KEY, ScanGpuPreset.OFF.code)
        }
        val presetEntries = remember {
            ScanGpuPreset.entries.associate { it.code to it.label }.toPersistentMap()
        }

        TakimiPrefScaffold(
            title = "Читалка, 144 Гц и сканы",
            onBack = navigator::pop,
            items = listOf(
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.READER_ENGINE,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.FORCE_HIGH_HZ_PREF_KEY, true),
                            title = TakimiSetting.READER_HIGH_HZ.title,
                            subtitle = "Удерживает высокий режим дисплея в читалке и при автоскролле",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.COMPACT_TRANSITION_PREF_KEY, true),
                            title = TakimiSetting.READER_COMPACT_TRANSITION.title,
                            subtitle = "Уменьшает огромную пустую плашку между главами",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.SOFT_CHAPTER_STOP_PREF_KEY, false),
                            title = TakimiSetting.READER_SOFT_STOP.title,
                            subtitle = "Останавливает инерцию свайпа на границе главы",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiTextCruiseControl.ENABLED_PREF_KEY, false),
                            title = TakimiSetting.READER_CRUISE.title,
                            subtitle = "Плавно замедляет скролл на диалогах (белые, чёрные, цветные и прозрачные баблы) и ускоряет на экшене",
                            onValueChanged = { enabled ->
                                TakimiTextCruiseControl.onEnabledChanged(enabled)
                                true
                            },
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(TakimiTextCruiseControl.STRENGTH_PREF_KEY, 1),
                            entries = persistentMapOf(
                                0 to "Мягкое (до 70% скорости)",
                                1 to "Среднее (до 52% скорости)",
                                2 to "Сильное (до 38% скорости)",
                            ),
                            title = TakimiSetting.READER_CRUISE_STRENGTH.title,
                            onValueChanged = { level ->
                                TakimiTextCruiseControl.onStrengthChanged(level)
                                true
                            },
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.SHOW_FPS_HUD_PREF_KEY, false),
                            title = TakimiSetting.READER_FPS.title,
                            subtitle = "Для быстрой проверки частоты обновления экрана",
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.READER_SCANS,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.ListPreference(
                            preference = defaultPresetPref,
                            entries = presetEntries,
                            title = TakimiSetting.READER_GPU_PRESET.title,
                            onValueChanged = { code ->
                                TakimiScanEnhancer.setDefaultPreset(ScanGpuPreset.fromCode(code), prefStore)
                                true
                            },
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanEnhancer.GAP_TRIM_PREF_KEY, false),
                            title = TakimiSetting.READER_GAP_TRIM.title,
                            // KMK -->
                            subtitle = stringResource(KMR.strings.takimi_strip_gaps_hint),
                            // KMK <--
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanEnhancer.SEAM_TRIM_PREF_KEY, false),
                            title = TakimiSetting.READER_SEAM_TRIM.title,
                            // KMK -->
                            subtitle = stringResource(KMR.strings.takimi_strip_seams_hint),
                            // KMK <--
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanEnhancer.SMART_AMOLED_BW_PREF_KEY, false),
                            title = TakimiSetting.READER_AMOLED.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanEnhancer.SHARPEN_PREF_KEY, false),
                            title = TakimiSetting.READER_SHARPEN.title,
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.READER_SCROLL,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.VOL_KEYS_SPEED_PREF_KEY, true),
                            title = TakimiSetting.READER_VOLUME_SPEED.title,
                            subtitle = "Во время активного автоскролла меняет скорость шагом ±0.2x",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.AUTOFADE_BAR_PREF_KEY, true),
                            title = TakimiSetting.READER_CONTROL_FADE.title,
                            subtitle = "Приглушает пульт до 22% через 3 секунды без нажатий",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.SHOW_ETA_PREF_KEY, true),
                            title = TakimiSetting.READER_ETA.title,
                            // KMK -->
                            subtitle = stringResource(KMR.strings.takimi_strip_eta_hint),
                            // KMK <--
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanEnhancer.CHAPTER_PROGRESS_BAR_PREF_KEY, false),
                            title = TakimiSetting.READER_CHAPTER_PROGRESS.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanlatorPinStore.AUTO_PIN_ENABLED_PREF_KEY, true),
                            title = TakimiSetting.READER_AUTO_PIN.title,
                            subtitle = "Запоминает последнего переводчика тайтла при чтении",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiScanlatorPinStore.SKIP_DUPE_BY_PIN_PREF_KEY, true),
                            title = TakimiSetting.READER_SKIP_DUPLICATES.title,
                            subtitle = "В читалке оставлять главы закреплённого переводчика и отмечать дубли прочитанными",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiBannerFilterStore.ENABLED_PREF_KEY, true),
                            title = TakimiSetting.READER_HIDE_BANNERS.title,
                            subtitle = "Автоматически скрывать повторяющиеся кредитки и рекламные страницы",
                        ),
                    ),
                ),
            ),
        )
    }
}

object SettingsTakimiNetworkScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiNetworkScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val prefStore = remember { Injekt.get<PreferenceStore>() }

        var schedulerStatus by remember { mutableStateOf("Проверка расписания…") }
        var repairingSchedule by remember { mutableStateOf(false) }
        val intervalPref = remember { Injekt.get<tachiyomi.domain.library.service.LibraryPreferences>().autoUpdateInterval() }
        val interval by intervalPref.collectPrefAsState()
        suspend fun refreshScheduler(repair: Boolean = false) {
            try {
                val scheduled = withIOContext {
                    if (repair) {
                        eu.kanade.tachiyomi.data.library.LibraryUpdateJob.reconcilePeriodicTask(context.applicationContext)
                    } else {
                        eu.kanade.tachiyomi.data.library.LibraryUpdateJob.isPeriodicUpdateScheduled(context.applicationContext)
                    }
                }
                schedulerStatus = when {
                    interval <= 0 && scheduled -> "Выключено в настройках, но задача ещё существует"
                    interval <= 0 -> "Автообновление выключено (интервал: никогда)"
                    scheduled -> "Задача зарегистрирована, интервал: $interval ч"
                    else -> "Периодическая задача отсутствует"
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                schedulerStatus = "Не удалось проверить расписание: ${e.message.orEmpty()}"
            }
        }
        LaunchedEffect(interval) { refreshScheduler() }

        val retryPref = remember { prefStore.getInt(TakimiReaderSession.AUTO_RETRY_COUNT_PREF_KEY, 2) }
        val daysPref = remember { prefStore.getInt(TakimiDownloadCleaner.CLEANUP_DAYS_PREF_KEY, 0) }
        val keepLastPref = remember { prefStore.getInt(TakimiDownloadCleaner.KEEP_LAST_PREF_KEY, 2) }
        // KMK -->
        var pendingCleanup by remember { mutableStateOf<TakimiDownloadCleaner.ManualCleanup?>(null) }
        var cleaning by remember { mutableStateOf(false) }
        fun confirmCleanup(request: TakimiDownloadCleaner.ManualCleanup) {
            if (pendingCleanup != request || cleaning) return
            pendingCleanup = null
            cleaning = true
            scope.launch {
                try {
                    val result = TakimiDownloadCleaner.cleanOldReadDownloads(request)
                    context.toast(
                        context.contextString(KMR.strings.takimi_cleanup_result, result.deletedChapters, result.affectedMangas),
                    )
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    context.toast(KMR.strings.takimi_cleanup_failed)
                } finally {
                    cleaning = false
                }
            }
        }
        pendingCleanup?.let { request ->
            AlertDialog(
                onDismissRequest = { pendingCleanup = null },
                title = { Text(stringResource(KMR.strings.takimi_cleanup_confirm_title)) },
                text = {
                    Text(stringResource(KMR.strings.takimi_cleanup_confirm_details, request.days, request.keepLast))
                },
                dismissButton = {
                    TextButton(onClick = { pendingCleanup = null }) { Text(stringResource(MR.strings.action_cancel)) }
                },
                confirmButton = {
                    TextButton(onClick = { confirmCleanup(request) }) { Text(stringResource(MR.strings.action_delete)) }
                },
            )
        }
        // KMK <--

        TakimiPrefScaffold(
            title = "Сеть и автоочистка",
            onBack = navigator::pop,
            items = listOf(
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.NETWORK_SCHEDULE,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.CustomPreference(
                            title = TakimiSetting.NETWORK_UPDATE_SCHEDULE.title,
                        ) {
                            Card(
                                modifier = Modifier
                                    .highlightBackground(LocalPreferenceHighlighted.current)
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                    .fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                            ) {
                                Column(
                                    modifier = Modifier.padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(TakimiSetting.NETWORK_UPDATE_SCHEDULE.title, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        text = schedulerStatus,
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    FilledTonalButton(
                                        modifier = Modifier.fillMaxWidth(),
                                        enabled = !repairingSchedule,
                                        onClick = {
                                            repairingSchedule = true
                                            scope.launch {
                                                try {
                                                    refreshScheduler(repair = true)
                                                } finally {
                                                    repairingSchedule = false
                                                }
                                            }
                                        },
                                    ) {
                                        Text(if (repairingSchedule) "Проверка расписания…" else "Проверить и восстановить расписание")
                                    }
                                }
                            }
                        },
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.NETWORK_RELEASE_CALENDAR.title,
                            subtitle = "Посмотреть прогноз выхода глав и пропавшие онгоинги",
                            onClick = { navigator.push(TakimiReleaseCalendarScreen) },
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiUpdateAccelerator.SMART_WINDOW_ENABLED_KEY, false),
                            title = TakimiSetting.NETWORK_SMART_WINDOW.title,
                            subtitle = "При автоматическом глобальном обновлении проверять онгоинги ближе к расчётной дате. Нужен ненулевой интервал автообновления библиотеки.",
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.NETWORK_READER,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.ListPreference(
                            preference = retryPref,
                            entries = persistentMapOf(
                                0 to "Выключено",
                                1 to "1 повтор",
                                2 to "2 повтора (по умолчанию)",
                                3 to "3 повтора",
                            ),
                            title = TakimiSetting.NETWORK_PAGE_RETRY.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.RATE_LIMITER_ENABLED_PREF_KEY, true),
                            title = TakimiSetting.NETWORK_THROTTLE.title,
                            subtitle = "Смягчает нагрузку на источник при ошибках 429/503 с приоритетом читалки",
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(TakimiReaderSession.PRELOAD_NEXT_CHAPTER_PREF_KEY, true),
                            title = TakimiSetting.NETWORK_PRELOAD.title,
                            subtitle = "Подгружает список страниц следующей главы за 3 страницы до конца текущей",
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.NETWORK_DOWNLOAD,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(SmartAheadDownloadPlanner.ENABLED_PREF_KEY, false),
                            title = TakimiSetting.DOWNLOAD_SMART_AHEAD.title,
                            subtitle = "Держать скачанными следующие главы только для тайтлов, которые вы сейчас читаете",
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(SmartAheadDownloadPlanner.AHEAD_COUNT_PREF_KEY, 2),
                            entries = persistentMapOf(
                                1 to "1 глава вперёд",
                                2 to "2 главы вперёд (по умолчанию)",
                                3 to "3 главы вперёд",
                                5 to "5 глав вперёд",
                            ),
                            title = TakimiSetting.DOWNLOAD_CHAPTER_BUFFER.title,
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = prefStore.getInt(SmartAheadDownloadPlanner.ACTIVE_WINDOW_DAYS_PREF_KEY, 5),
                            entries = persistentMapOf(
                                3 to "Читались за 3 дня",
                                5 to "Читались за 5 дней",
                                7 to "Читались за 7 дней",
                                14 to "Читались за 14 дней",
                            ),
                            title = TakimiSetting.DOWNLOAD_ACTIVITY_WINDOW.title,
                        ),
                        Preference.PreferenceItem.SwitchPreference(
                            preference = prefStore.getBoolean(SmartAheadDownloadPlanner.WIFI_ONLY_PREF_KEY, true),
                            title = TakimiSetting.DOWNLOAD_WIFI_ONLY.title,
                        ),
                        // KMK --> Disabled preference rows are hidden. Keep this status searchable without binding the legacy flag.
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.DOWNLOAD_DELETE_READ_AUTO.title,
                            subtitle = stringResource(KMR.strings.takimi_smart_cleanup_paused),
                            widget = { Switch(checked = false, onCheckedChange = null, enabled = false) },
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.DOWNLOAD_RUN_NOW.title,
                            subtitle = stringResource(KMR.strings.takimi_smart_run_once),
                            onClick = {
                                scope.launch {
                                    try {
                                        val (queued, _) = TakimiV21Coordinator.runSmartAheadDownloads(context, ignoreConstraints = true)
                                        context.toast(context.contextString(KMR.strings.takimi_smart_queued, queued))
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        context.toast(KMR.strings.takimi_smart_queue_failed)
                                    }
                                }
                            },
                        ),
                        // KMK <--
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.NETWORK_CLEANUP,
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.ListPreference(
                            preference = daysPref,
                            entries = persistentMapOf(
                                0 to "Выключено",
                                3 to "Старше 3 дней",
                                7 to "Старше 7 дней",
                                14 to "Старше 14 дней",
                                30 to "Старше 30 дней",
                            ),
                            title = TakimiSetting.CLEANUP_DELETE_READ.title,
                        ),
                        Preference.PreferenceItem.ListPreference(
                            preference = keepLastPref,
                            entries = persistentMapOf(
                                0 to "Не оставлять",
                                1 to "Оставлять 1 главу",
                                2 to "Оставлять 2 главы",
                                5 to "Оставлять 5 глав",
                            ),
                            title = TakimiSetting.CLEANUP_KEEP_RECENT.title,
                        ),
                        Preference.PreferenceItem.TextPreference(
                            title = TakimiSetting.CLEANUP_RUN_NOW.title,
                            // KMK -->
                            subtitle = stringResource(
                                if (cleaning) KMR.strings.takimi_cleanup_running else KMR.strings.takimi_cleanup_scope,
                            ),
                            onClick = if (cleaning) null else ({ pendingCleanup = TakimiDownloadCleaner.manualCleanup(prefStore) }),
                            // KMK <--
                        ),
                    ),
                ),
            ),
        )
    }
}

object SettingsTakimiBackupScreen : Screen() {
    private const val MAX_CLIPBOARD_CHARS = 128 * 1024

    @Suppress("unused")
    private fun readResolve(): Any = SettingsTakimiBackupScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val clipboardManager = LocalClipboardManager.current
        val scope = rememberCoroutineScope()
        val prefStore = remember { Injekt.get<PreferenceStore>() }
        var fileExportStatus by rememberSaveable { mutableStateOf<String?>(null) }
        var fileImportStatus by rememberSaveable { mutableStateOf<String?>(null) }
        var clipboardExportStatus by rememberSaveable { mutableStateOf<String?>(null) }
        var clipboardImportStatus by rememberSaveable { mutableStateOf<String?>(null) }
        var isBusy by remember { mutableStateOf(false) }

        // Keep the prepared snapshot only in process memory, never in saved-state or clipboard.
        var stagedExport by remember { mutableStateOf<ByteArray?>(null) }
        val exportLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json"),
        ) { uri ->
            val payload = stagedExport
            stagedExport = null
            if (uri == null) {
                isBusy = false
            } else if (payload == null) {
                isBusy = false
                val msg = "Подготовленный бэкап недоступен. Повторите экспорт."
                fileExportStatus = msg
                context.toast(msg)
            } else {
                isBusy = true
                scope.launch {
                    try {
                        val msg = withIOContext {
                            try {
                                // KMK -->
                                writeNewDocument(context.contentResolver, uri, payload)
                                // KMK <--
                                "Файл сохранён и проверен"
                            } catch (e: kotlinx.coroutines.CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                "Не удалось записать или проверить новый файл. Существующий непустой файл не перезаписывается."
                            }
                        }
                        fileExportStatus = msg
                        context.toast(msg)
                    } finally {
                        isBusy = false
                    }
                }
            }
        }

        val importLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null && !isBusy) {
                isBusy = true
                scope.launch {
                    try {
                        val msg = try {
                            val raw = withIOContext {
                                val caller = currentCoroutineContext()
                                val input = context.contentResolver.openInputStream(uri)
                                    ?: throw IOException("Backup input unavailable")
                                input.source().use { source ->
                                    BoundedBackupPayload.read(source, checkCancelled = { caller.ensureActive() })
                                        .decodeToString(throwOnInvalidSequence = true)
                                }
                            }
                            TakimiBackupManager.importPortableJson(raw, prefStore).message
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            "Ошибка чтения или восстановления файла. Если импорт начался, часть данных могла быть применена."
                        }
                        fileImportStatus = msg
                        context.toast(msg)
                    } finally {
                        isBusy = false
                    }
                }
            }
        }

        fun actionRow(title: String, icon: ImageVector, status: String?, onClick: () -> Unit) =
            Preference.PreferenceItem.CustomPreference(title) {
                TextPreferenceWidget(title = title, icon = icon, subtitle = status, onPreferenceClick = if (isBusy) null else onClick)
            }

        TakimiPrefScaffold(
            title = TakimiSettingsGroup.BACKUP_SCREEN_TITLE,
            subtitle = "Настройки и дополнительные данные · JSON",
            onBack = navigator::pop,
            bottomBar = {
                TextPreferenceWidget(
                    modifier = Modifier.navigationBarsPadding(),
                    title = "Резервная копия библиотеки .tachibk",
                    subtitle = "При переезде сначала восстановите библиотеку. Старые JSON с локальными ID подходят только для исходной базы.",
                    icon = Icons.Outlined.Storage,
                    onPreferenceClick = if (isBusy) null else ({ navigator.push(SettingsDataScreen) }),
                )
            },
            items = listOf(
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.BACKUP_EXPORT,
                    preferenceItems = persistentListOf(
                        actionRow(
                            title = TakimiSetting.BACKUP_EXPORT_FILE.title,
                            icon = Icons.Outlined.Save,
                            status = fileExportStatus,
                            onClick = {
                                if (isBusy) return@actionRow
                                fileExportStatus = null
                                isBusy = true
                                scope.launch {
                                    var pickerLaunched = false
                                    try {
                                        val payload = withIOContext {
                                            TakimiBackupManager.exportPortableJson(prefStore).toByteArray(Charsets.UTF_8)
                                                .also(BoundedBackupPayload::checkEncodedSize)
                                        }
                                        currentCoroutineContext().ensureActive()
                                        stagedExport = payload
                                        exportLauncher.launch("takimisu_backup_v3.json")
                                        pickerLaunched = true
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (e: eu.kanade.tachiyomi.ui.manga.PortableSnapshotPolicy.IncompleteExport) {
                                        val msg = "Бэкап не подготовлен: потерянных или неоднозначных связей — ${e.missingReferences}. Данные не удалены."
                                        fileExportStatus = msg
                                        context.toast(msg)
                                    } catch (_: Exception) {
                                        val msg = "Не удалось подготовить бэкап. Проверьте состояние хранилищ."
                                        fileExportStatus = msg
                                        context.toast(msg)
                                    } finally {
                                        if (!pickerLaunched) {
                                            stagedExport = null
                                            isBusy = false
                                        }
                                    }
                                }
                            },
                        ),
                        actionRow(
                            title = TakimiSetting.BACKUP_EXPORT_CLIPBOARD.title,
                            icon = Icons.Outlined.ContentCopy,
                            status = clipboardExportStatus,
                            onClick = {
                                if (isBusy) return@actionRow
                                clipboardExportStatus = null
                                isBusy = true
                                scope.launch {
                                    try {
                                        val json = try {
                                            TakimiBackupManager.exportPortableJson(prefStore)
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            val msg = "Не удалось подготовить бэкап. Проверьте состояние хранилищ."
                                            clipboardExportStatus = msg
                                            context.toast(msg)
                                            return@launch
                                        }
                                        val msg = if (json.length > MAX_CLIPBOARD_CHARS) {
                                            "Бэкап слишком большой для буфера обмена — сохраните в файл .json"
                                        } else {
                                            try {
                                                clipboardManager.setText(AnnotatedString(json))
                                                "JSON скопирован в буфер обмена"
                                            } catch (_: Exception) {
                                                "Не удалось записать JSON в буфер обмена"
                                            }
                                        }
                                        clipboardExportStatus = msg
                                        context.toast(msg)
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                        ),
                    ),
                ),
                Preference.PreferenceGroup(
                    title = TakimiSettingsGroup.BACKUP_IMPORT,
                    preferenceItems = persistentListOf(
                        actionRow(
                            title = TakimiSetting.BACKUP_IMPORT_FILE.title,
                            icon = Icons.Outlined.FolderOpen,
                            status = fileImportStatus,
                            onClick = {
                                if (!isBusy) {
                                    fileImportStatus = null
                                    try {
                                        importLauncher.launch(arrayOf("application/json", "text/plain", "*/*"))
                                    } catch (_: ActivityNotFoundException) {
                                        val msg = "Не удалось открыть выбор файла"
                                        fileImportStatus = msg
                                        context.toast(msg)
                                    }
                                }
                            },
                        ),
                        actionRow(
                            title = TakimiSetting.BACKUP_IMPORT_CLIPBOARD.title,
                            icon = Icons.Outlined.ContentPaste,
                            status = clipboardImportStatus,
                            onClick = {
                                if (isBusy) return@actionRow
                                clipboardImportStatus = null
                                isBusy = true
                                scope.launch {
                                    try {
                                        val msg = try {
                                            val raw = clipboardManager.getText()?.text.orEmpty()
                                            if (raw.length > MAX_CLIPBOARD_CHARS) {
                                                "Конфиг слишком большой для буфера обмена. Используйте файл .json."
                                            } else {
                                                TakimiBackupManager.importPortableJson(raw, prefStore).message
                                            }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            "Не удалось прочитать или восстановить конфиг. Возможен частичный импорт."
                                        }
                                        clipboardImportStatus = msg
                                        context.toast(msg)
                                    } finally {
                                        isBusy = false
                                    }
                                }
                            },
                        ),
                    ),
                ),
            ),
        )
    }
}
