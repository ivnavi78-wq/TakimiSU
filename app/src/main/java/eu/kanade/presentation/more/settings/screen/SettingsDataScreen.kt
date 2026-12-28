package eu.kanade.presentation.more.settings.screen

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import com.google.zxing.client.android.Intents
import com.hippo.unifile.UniFile
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.more.settings.LocalPreferenceHighlighted
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.SettingsSecurityScreen.PasswordDialog
import eu.kanade.presentation.more.settings.screen.data.CreateBackupScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.more.settings.screen.data.StorageInfo
import eu.kanade.presentation.more.settings.screen.data.SyncSettingsSelector
import eu.kanade.presentation.more.settings.screen.data.SyncTriggerOptionsScreen
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TrailingWidgetBuffer
import eu.kanade.presentation.more.settings.widget.highlightBackground
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.PagePreviewCache
import eu.kanade.tachiyomi.data.export.LibraryExporter
import eu.kanade.tachiyomi.data.export.LibraryExporter.ExportOptions
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.service.DriveSignInLaunchFailure
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveSyncService
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.storage.service.StorageManager.Companion.allowAccessStorage
import tachiyomi.domain.storage.service.StorageManager.Companion.isAccessibleDirectory
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.runtime.collectAsState as collectFlowAsState

object SettingsDataScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsDataScreen

    val restorePreferenceKeyString = MR.strings.label_backup
    const val HELP_URL = "https://komikku-app.github.io/docs/faq/storage"

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.label_data_storage

    @Composable
    override fun RowScope.AppBarAction() {
        val uriHandler = LocalUriHandler.current
        IconButton(onClick = { uriHandler.openUri(HELP_URL) }) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = stringResource(MR.strings.tracking_guide),
            )
        }
    }

    @Composable
    override fun getPreferences(): List<Preference> {
        val backupPreferences = Injekt.get<BackupPreferences>()
        val storagePreferences = Injekt.get<StoragePreferences>()

        val syncPreferences = remember { Injekt.get<SyncPreferences>() }
        val syncService by syncPreferences.syncService().collectAsState()

        val storageGroups = getStorageAndCacheGroups(storagePreferences)
        return storageGroups.take(1) +
            getBackupAndRestoreGroups(backupPreferences) +
            getSyncPreferences(syncPreferences = syncPreferences, syncService = syncService) +
            storageGroups.drop(1) +
            getExportGroup()
    }

    @Composable
    fun storageLocationPicker(
        // KMK -->
        storage: StoragePreferences,
        // KMK <--
    ): ManagedActivityResultLauncher<Uri?, Uri?> {
        val context = LocalContext.current

        // KMK -->
        val scope = rememberCoroutineScope()
        return rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocumentTree(),
        ) { uri ->
            if (uri != null) {
                scope.launch {
                    try {
                        val persisted = withContext(Dispatchers.IO) {
                            val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                            // Some providers permit continued access but reject persistable grants.
                            val granted = try {
                                context.contentResolver.takePersistableUriPermission(uri, flags)
                                true
                            } catch (_: SecurityException) {
                                false
                            }
                            val selected = checkNotNull(UniFile.fromUri(context, uri))
                            storage.selectDirectory(selected.uri.toString())
                            granted
                        }
                        if (!persisted) context.toast(MR.strings.file_picker_uri_permission_unsupported)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        context.toast(MR.strings.file_picker_error)
                    }
                }
            }
        }
        // KMK <--
    }

    @Composable
    fun storageLocationText(
        // KMK -->
        storage: StoragePreferences,
        onAccessChange: ((Boolean) -> Unit)? = null,
        // KMK <--
    ): String {
        val context = LocalContext.current
        // KMK -->
        val selection by remember(storage) { storage.locations() }.collectFlowAsState(remember(storage) { storage.location() })
        val storageDir = selection.uri
        var location by remember(selection, context) {
            mutableStateOf<StorageLocationState>(StorageLocationState.Loading)
        }

        LaunchedEffect(selection, context) {
            onAccessChange?.invoke(false)
            if (storageDir.isBlank()) return@LaunchedEffect
            location = try {
                withContext(Dispatchers.IO) {
                    val file = UniFile.fromUri(context, storageDir.toUri())
                    if (file?.isAccessibleDirectory == true) {
                        StorageLocationState.Available(file.displayablePath)
                    } else {
                        StorageLocationState.Unavailable
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                StorageLocationState.Unavailable
            }
            onAccessChange?.invoke(location is StorageLocationState.Available)
        }

        if (storageDir.isBlank()) return stringResource(MR.strings.no_location_set)
        return when (val result = location) {
            StorageLocationState.Loading -> stringResource(MR.strings.loading)
            StorageLocationState.Unavailable -> stringResource(MR.strings.invalid_location, storageDir)
            is StorageLocationState.Available -> result.path
        }
        // KMK <--
    }

    // KMK -->
    private sealed interface StorageLocationState {
        data object Loading : StorageLocationState
        data object Unavailable : StorageLocationState
        data class Available(val path: String) : StorageLocationState
    }
    // KMK <--

    @Composable
    private fun getStorageLocationPref(
        storagePreferences: StoragePreferences,
    ): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        // KMK -->
        val scope = rememberCoroutineScope()
        val pickStorageLocation = storageLocationPicker(storagePreferences)
        // KMK <--

        return Preference.PreferenceItem.TextPreference(
            title = stringResource(MR.strings.pref_storage_location),
            subtitle = storageLocationText(/* KMK --> */storagePreferences/* KMK <-- */),
            onClick = {
                // KMK -->
                scope.launch {
                    try {
                        allowAccessStorage(context, storagePreferences) { pickStorageLocation.launch(null) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        context.toast(MR.strings.file_picker_error)
                    }
                }
                // KMK <--
            },
        )
    }

    @Composable
    private fun getBackupAndRestoreGroups(backupPreferences: BackupPreferences): List<Preference> {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        val lastAutoBackup by backupPreferences.lastAutoBackupTimestamp().collectAsState()

        val restoreActive by remember(context) { BackupRestoreJob.restoreWork(context) }.collectFlowAsState(initial = null)
        // KMK -->
        val chooseBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            if (it == null) {
                context.toast(MR.strings.file_null_uri_error)
                return@rememberLauncherForActivityResult
            }

            try {
                context.contentResolver.takePersistableUriPermission(it, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (_: SecurityException) {
                // Some providers keep only the temporary grant. Keep the immediate restore path available.
                context.toast(MR.strings.file_picker_uri_permission_unsupported)
            }
            navigator.push(RestoreBackupScreen(it.toString()))
        }
        // KMK <--

        val createTitle = stringResource(MR.strings.pref_create_backup)
        val restoreTitle = stringResource(MR.strings.pref_restore_backup)
        val restoreLabel = if (restoreActive == true) stringResource(MR.strings.restore_in_progress) else restoreTitle
        return listOf(
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.label_backup),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.CustomPreference(title = createTitle, searchAliases = listOf(restoreTitle)) {
                        val create: () -> Unit = { navigator.push(CreateBackupScreen()) }
                        val restore: () -> Unit = {
                            if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) context.toast(MR.strings.restore_miui_warning)
                            try {
                                chooseBackup.launch(arrayOf("*/*"))
                            } catch (_: ActivityNotFoundException) {
                                context.toast(MR.strings.file_picker_error)
                            }
                        }
                        Column(
                            modifier = Modifier
                                .highlightBackground(LocalPreferenceHighlighted.current)
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                                if (maxWidth.value >= 240f * LocalDensity.current.fontScale) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        BackupActionTile(createTitle, Icons.Outlined.Archive, true, Modifier.weight(1f), create)
                                        BackupActionTile(restoreLabel, Icons.Outlined.FolderOpen, false, Modifier.weight(1f), restore, enabled = restoreActive == false)
                                    }
                                } else {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        BackupActionTile(createTitle, Icons.Outlined.Archive, true, Modifier.fillMaxWidth(), create)
                                        BackupActionTile(restoreLabel, Icons.Outlined.FolderOpen, false, Modifier.fillMaxWidth(), restore, enabled = restoreActive == false)
                                    }
                                }
                            }
                            Text(
                                text = "Библиотека, история, категории и выбранные настройки · .tachibk",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                    // KMK -->
                    // Keep scheduled and manual copies together; other file formats have a separate transfer group.
                    // Automatic backups
                    Preference.PreferenceItem.ListPreference(
                        preference = backupPreferences.backupInterval(),
                        entries = persistentMapOf(
                            0 to stringResource(MR.strings.off),
                            1 to stringResource(MR.strings.update_1hour),
                            3 to stringResource(MR.strings.update_3hour),
                            6 to stringResource(MR.strings.update_6hour),
                            12 to stringResource(MR.strings.update_12hour),
                            24 to stringResource(MR.strings.update_24hour),
                            48 to stringResource(MR.strings.update_48hour),
                            168 to stringResource(MR.strings.update_weekly),
                        ),
                        title = stringResource(MR.strings.pref_backup_interval),
                        onValueChanged = {
                            BackupCreateJob.setupTask(context, it)
                            true
                        },
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = "Последняя автоматическая копия",
                        subtitle = if (lastAutoBackup > 0L) relativeTimeSpanString(lastAutoBackup) else "Ещё не создана",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = backupPreferences.showRestoringProgressBanner(),
                        title = stringResource(KMR.strings.pref_show_restoring_progress_banner),
                    ),
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.backup_info)),
                    // KMK <--
                ),
            ),
        )
    }

    @Composable
    private fun BackupActionTile(
        title: String,
        icon: ImageVector,
        primary: Boolean,
        modifier: Modifier,
        onClick: () -> Unit,
        enabled: Boolean = true,
    ) {
        val colors = MaterialTheme.colorScheme
        Surface(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier,
            shape = MaterialTheme.shapes.large,
            color = if (primary) colors.primary else colors.secondaryContainer,
            contentColor = if (primary) colors.onPrimary else colors.onSecondaryContainer,
        ) {
            Column(
                modifier = Modifier.heightIn(min = 100.dp).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(icon, contentDescription = null)
                Text(title, style = MaterialTheme.typography.titleSmall)
            }
        }
    }

    @Composable
    private fun getStorageAndCacheGroups(storagePreferences: StoragePreferences): List<Preference> {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val libraryPreferences = remember { Injekt.get<LibraryPreferences>() }

        val chapterCache = remember { Injekt.get<ChapterCache>() }
        var cacheReadableSizeSema by remember { mutableIntStateOf(0) }
        val cacheReadableSize by produceState<String?>(null, cacheReadableSizeSema) {
            value = withContext(Dispatchers.IO) { chapterCache.readableSize }
        }

        // SY -->
        val pagePreviewCache = remember { Injekt.get<PagePreviewCache>() }
        var pagePreviewReadableSizeSema by remember { mutableIntStateOf(0) }
        val pagePreviewReadableSize by produceState<String?>(null, pagePreviewReadableSizeSema) {
            value = withContext(Dispatchers.IO) { pagePreviewCache.readableSize }
        }
        // SY <--

        return listOf(
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_storage_usage),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.CustomPreference(
                        title = stringResource(MR.strings.pref_storage_usage),
                    ) {
                        StorageInfo(
                            modifier = Modifier
                                .highlightBackground(LocalPreferenceHighlighted.current)
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    },
                ),
            ),
            Preference.PreferenceGroup(
                title = "Папка хранения",
                preferenceItems = persistentListOf(
                    getStorageLocationPref(storagePreferences),
                    Preference.PreferenceItem.InfoPreference(stringResource(MR.strings.pref_storage_location_info)),
                ),
            ),
            Preference.PreferenceGroup(
                title = "Кэш",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.pref_clear_chapter_cache),
                        subtitle = cacheReadableSize?.let { stringResource(MR.strings.used_cache, it) } ?: "Подсчёт размера…",
                        onClick = {
                            scope.launchNonCancellable {
                                try {
                                    val deletedFiles = chapterCache.clear()
                                    withUIContext {
                                        context.toast(context.stringResource(MR.strings.cache_deleted, deletedFiles))
                                        cacheReadableSizeSema++
                                    }
                                } catch (e: Throwable) {
                                    logcat(LogPriority.ERROR, e)
                                    withUIContext { context.toast(MR.strings.cache_delete_error) }
                                }
                            }
                        },
                    ),
                    // SY -->
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(SYMR.strings.pref_clear_page_preview_cache),
                        subtitle = pagePreviewReadableSize?.let { stringResource(MR.strings.used_cache, it) } ?: "Подсчёт размера…",
                        onClick = {
                            scope.launchNonCancellable {
                                try {
                                    val deletedFiles = pagePreviewCache.clear()
                                    withUIContext {
                                        context.toast(context.stringResource(MR.strings.cache_deleted, deletedFiles))
                                        pagePreviewReadableSizeSema++
                                    }
                                } catch (e: Throwable) {
                                    logcat(LogPriority.ERROR, e)
                                    withUIContext { context.toast(MR.strings.cache_delete_error) }
                                }
                            }
                        },
                    ),
                    // SY <--
                    Preference.PreferenceItem.SwitchPreference(
                        preference = libraryPreferences.autoClearChapterCache(),
                        title = stringResource(MR.strings.pref_auto_clear_chapter_cache),
                    ),
                ),
            ),
        )
    }

    @Composable
    private fun getExportGroup(): Preference.PreferenceGroup {
        // KMK -->
        var showDialog by rememberSaveable { mutableStateOf(false) }
        var exportOptions by rememberSaveable(
            stateSaver = listSaver<ExportOptions, Boolean>(
                save = { listOf(it.includeTitle, it.includeAuthor, it.includeArtist) },
                restore = { ExportOptions(includeTitle = it[0], includeAuthor = it[1], includeArtist = it[2]) },
            ),
        ) {
            mutableStateOf(
                ExportOptions(
                    includeTitle = true,
                    includeAuthor = true,
                    includeArtist = true,
                ),
            )
        }
        // KMK <--

        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val getFavorites = remember { Injekt.get<GetFavorites>() }
        val navigator = LocalNavigator.currentOrThrow

        val saveFileLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("text/csv"),
        ) { uri ->
            uri?.let {
                val selectedOptions = exportOptions
                scope.launch {
                    try {
                        LibraryExporter.exportToCsv(
                            context = context,
                            uri = it,
                            favorites = getFavorites.await(),
                            options = selectedOptions,
                            onExportComplete = {
                                scope.launch(Dispatchers.Main) {
                                    context.toast(MR.strings.library_exported)
                                }
                            },
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        context.toast("Не удалось экспортировать список библиотеки")
                    }
                }
            }
        }

        if (showDialog) {
            CsvColumnSheet(
                options = exportOptions,
                onConfirm = { options ->
                    exportOptions = options
                    try {
                        saveFileLauncher.launch("takimisu_library.csv")
                    } catch (_: ActivityNotFoundException) {
                        context.toast(MR.strings.file_picker_error)
                    }
                },
                onDismissRequest = { showDialog = false },
            )
        }

        return Preference.PreferenceGroup(
            // KMK -->
            title = stringResource(KMR.strings.takimi_data_transfer_title),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.TextPreference(
                    title = TakimiSettingsGroup.BACKUP_SCREEN_TITLE,
                    subtitle = "Дополнительные данные TakimiSU отдельно от библиотеки (.json)",
                    onClick = { navigator.push(SettingsTakimiBackupScreen) },
                ),
                // KMK <--
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.library_list),
                    subtitle = "Таблица CSV · названия, авторы и художники",
                    onClick = { showDialog = true },
                ),
            ),
        )
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun CsvColumnSheet(
        options: ExportOptions,
        onConfirm: (ExportOptions) -> Unit,
        onDismissRequest: () -> Unit,
    ) {
        // KMK -->
        var titleSelected by rememberSaveable(options.includeTitle) { mutableStateOf(options.includeTitle) }
        var authorSelected by rememberSaveable(options.includeAuthor) { mutableStateOf(options.includeAuthor) }
        var artistSelected by rememberSaveable(options.includeArtist) { mutableStateOf(options.includeArtist) }

        ModalBottomSheet(onDismissRequest = onDismissRequest, containerColor = MaterialTheme.colorScheme.surface) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(stringResource(KMR.strings.csv_export_title), style = MaterialTheme.typography.titleLarge)
                    Text(
                        stringResource(KMR.strings.csv_export_columns),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Surface(shape = MaterialTheme.shapes.large, color = Color.Transparent) {
                        Column {
                            ExportColumnRow(stringResource(MR.strings.title), titleSelected) { titleSelected = it }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                            ExportColumnRow(stringResource(MR.strings.author), authorSelected) { authorSelected = it }
                            HorizontalDivider(Modifier.padding(horizontal = 12.dp))
                            ExportColumnRow(stringResource(MR.strings.artist), artistSelected) { artistSelected = it }
                        }
                    }
                }
                Button(
                    modifier = Modifier.fillMaxWidth(),
                    enabled = titleSelected || authorSelected || artistSelected,
                    onClick = {
                        onConfirm(
                            ExportOptions(
                                includeTitle = titleSelected,
                                includeAuthor = authorSelected,
                                includeArtist = artistSelected,
                            ),
                        )
                        onDismissRequest()
                    },
                ) {
                    Text(stringResource(KMR.strings.backup_choose_destination))
                }
            }
        }
        // KMK <--
    }

    // KMK -->
    @Composable
    private fun ExportColumnRow(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Checkbox(checked = checked, onCheckedChange = null)
            Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
        }
    }
    // KMK <--

    // SY -->
    @Composable
    private fun getSyncPreferences(syncPreferences: SyncPreferences, syncService: Int): List<Preference> {
        val context = LocalContext.current
        return listOf(
            Preference.PreferenceGroup(
                title = stringResource(SYMR.strings.pref_sync_service_category),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = syncPreferences.syncService(),
                        entries = persistentMapOf(
                            SyncManager.SyncService.NONE.value to stringResource(MR.strings.off),
                            SyncManager.SyncService.SYNCYOMI.value to stringResource(SYMR.strings.syncyomi),
                            SyncManager.SyncService.GOOGLE_DRIVE.value to stringResource(SYMR.strings.google_drive),
                            // KMK -->
                            SyncManager.SyncService.WEB_DAV.value to stringResource(KMR.strings.web_dav),
                            // KMK <--
                        ),
                        title = stringResource(SYMR.strings.pref_sync_service),
                        onValueChanged = {
                            // Commit the selection and invalidate pending OAuth under the same monitor.
                            GoogleDriveService.selectSyncService(syncPreferences, it)
                            // KMK -->
                            SyncDataJob.setupTask(context)
                            // KMK <--
                            false // Already stored; do not write the selection again outside the monitor.
                        },
                    ),
                ),
            ),
        ) + getSyncServicePreferences(syncPreferences, syncService)
    }

    @Composable
    private fun getSyncServicePreferences(syncPreferences: SyncPreferences, syncService: Int): List<Preference> {
        val syncServiceType = SyncManager.SyncService.fromInt(syncService)

        // KMK -->
        val drive = syncServiceType == SyncManager.SyncService.GOOGLE_DRIVE
        val hasCredentials = drive && remember(syncPreferences) { syncPreferences.driveCredentialChanges() }
            .collectFlowAsState(initial = syncPreferences.hasDriveCredentials()).value
        val basePreferences = getBasePreferences(syncServiceType, syncPreferences, hasCredentials)
        if (syncServiceType == SyncManager.SyncService.NONE) return basePreferences
        if (drive && (!syncPreferences.driveConfigured || !hasCredentials)) return basePreferences

        val preferences = basePreferences + getAdditionalPreferences(syncPreferences, syncServiceType)
        return if (drive) {
            preferences + Preference.PreferenceGroup(title = "Удаление облачных данных", preferenceItems = persistentListOf(getGoogleDrivePurge()))
        } else {
            preferences
        }
        // KMK <--
    }

    @Composable
    private fun getBasePreferences(
        syncServiceType: SyncManager.SyncService,
        syncPreferences: SyncPreferences,
        // KMK -->
        hasDriveCredentials: Boolean,
        // KMK <--
    ): List<Preference> {
        val navigator = LocalNavigator.currentOrThrow
        val preferences = when (syncServiceType) {
            SyncManager.SyncService.NONE -> emptyList()
            SyncManager.SyncService.SYNCYOMI -> getSelfHostPreferences(syncPreferences)
            // KMK -->
            SyncManager.SyncService.GOOGLE_DRIVE -> getGoogleDrivePreferences(syncPreferences.driveConfigured, hasDriveCredentials)
            SyncManager.SyncService.WEB_DAV -> getWebDavPreferences(syncPreferences)
            // KMK <--
        }

        return if (syncServiceType != SyncManager.SyncService.NONE) {
            listOf(
                Preference.PreferenceGroup(
                    title = "Подключение",
                    preferenceItems = preferences.toImmutableList(),
                ),
                Preference.PreferenceGroup(
                    title = "Данные синхронизации",
                    preferenceItems = persistentListOf(
                        Preference.PreferenceItem.TextPreference(
                            title = stringResource(SYMR.strings.pref_choose_what_to_sync),
                            onClick = { navigator.push(SyncSettingsSelector()) },
                        ),
                    ),
                ),
            )
        } else {
            preferences
        }
    }

    @Composable
    private fun getAdditionalPreferences(
        syncPreferences: SyncPreferences,
        syncServiceType: SyncManager.SyncService,
    ): List<Preference> {
        return listOf(
            getSyncNowPref(includeManualSync = syncServiceType != SyncManager.SyncService.GOOGLE_DRIVE),
            getAutomaticSyncGroup(syncPreferences),
        )
    }

    // KMK -->
    @Composable
    private fun getGoogleDrivePreferences(
        hasOAuthConfiguration: Boolean,
        hasCredentials: Boolean,
    ): List<Preference.PreferenceItem<out Any, out Any>> {
        val context = LocalContext.current
        val googleDriveSync = Injekt.get<GoogleDriveService>()
        val uriHandler = LocalUriHandler.current
        // KMK <--
        val signInTitle = stringResource(SYMR.strings.pref_google_drive_sign_in)
        val syncNowTitle = stringResource(SYMR.strings.pref_sync_now)
        val syncNow = manualSyncAction()
        val signIn: () -> Unit = {
            try {
                googleDriveSync.launchSignIn { context.startActivity(it) }
            } catch (e: Exception) {
                val detail = (e as? DriveSignInLaunchFailure)?.stage
                    ?: "Не удалось запустить вход в браузере"
                logcat(LogPriority.WARN) { "Unable to launch Google Drive authorization: $detail" }
                context.toast(context.stringResource(SYMR.strings.google_drive_login_failed, detail))
            }
        }
        return listOfNotNull(
            Preference.PreferenceItem.CustomPreference(title = signInTitle, searchAliases = listOf(syncNowTitle)) {
                Card(
                    modifier = Modifier
                        .highlightBackground(LocalPreferenceHighlighted.current)
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .fillMaxWidth(),
                    shape = MaterialTheme.shapes.extraLarge,
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Icon(Icons.Outlined.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(SYMR.strings.google_drive), style = MaterialTheme.typography.titleLarge)
                                Text(
                                    text = if (hasCredentials) "Учётные данные сохранены" else "Аккаунт не подключён",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (!hasOAuthConfiguration) {
                            Text(
                                // KMK -->
                                stringResource(KMR.strings.takimi_drive_unavailable),
                                // KMK <--
                                color = MaterialTheme.colorScheme.error,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        FilledTonalButton(
                            onClick = if (hasCredentials) syncNow else signIn,
                            enabled = hasOAuthConfiguration,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (hasCredentials) syncNowTitle else signInTitle)
                        }
                        if (hasCredentials && hasOAuthConfiguration) {
                            TextButton(onClick = signIn, modifier = Modifier.fillMaxWidth()) {
                                Text(signInTitle)
                            }
                        }
                    }
                }
            },
            if (hasCredentials) getGoogleDriveDisconnect(googleDriveSync) else null,
            Preference.PreferenceItem.TextPreference(
                title = stringResource(SYMR.strings.pref_google_drive_manage_access),
                subtitle = stringResource(SYMR.strings.pref_google_drive_manage_access_summary),
                onClick = {
                    try {
                        uriHandler.openUri("https://myaccount.google.com/connections")
                    } catch (_: Exception) {
                        context.toast(SYMR.strings.google_drive_disconnect_failed)
                    }
                },
            ),
        )
    }

    @Composable
    private fun getGoogleDriveDisconnect(service: GoogleDriveService): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        // KMK --> Bind a confirmation to the selected account, including restored connection preferences.
        var pendingConnection by remember { mutableStateOf<GoogleDriveService.Connection?>(null) }
        val connection = pendingConnection
        if (connection != null) {
            AlertDialog(
                onDismissRequest = { pendingConnection = null },
                title = { Text(stringResource(SYMR.strings.pref_google_drive_disconnect)) },
                text = { Text(stringResource(SYMR.strings.pref_google_drive_disconnect_message)) },
                dismissButton = {
                    TextButton(onClick = { pendingConnection = null }) { Text(stringResource(MR.strings.action_cancel)) }
                },
                confirmButton = {
                    TextButton(onClick = {
                        pendingConnection = null
                        scope.launch {
                            try {
                                service.disconnect(connection)
                                context.toast(SYMR.strings.google_drive_disconnected)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                context.toast(SYMR.strings.google_drive_disconnect_failed)
                            }
                        }
                    }) { Text(stringResource(SYMR.strings.pref_google_drive_disconnect)) }
                },
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.pref_google_drive_disconnect),
            onClick = { pendingConnection = service.captureConnection() },
        )
        // KMK <--
    }

    @Composable
    private fun getGoogleDrivePurge(): Preference.PreferenceItem.CustomPreference {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var pendingPurge by remember { mutableStateOf<GoogleDriveSyncService?>(null) }

        val confirmedTarget = pendingPurge
        if (confirmedTarget != null) {
            PurgeConfirmationDialog(
                onConfirm = {
                    pendingPurge = null
                    scope.launch {
                        val result = confirmedTarget.deleteSyncDataFromGoogleDrive()
                        when (result) {
                            GoogleDriveSyncService.DeleteSyncDataStatus.NOT_INITIALIZED -> context.toast(
                                SYMR.strings.google_drive_not_signed_in,
                                duration = 5000,
                            )
                            GoogleDriveSyncService.DeleteSyncDataStatus.NO_FILES -> context.toast(
                                SYMR.strings.google_drive_sync_data_not_found,
                                duration = 5000,
                            )
                            GoogleDriveSyncService.DeleteSyncDataStatus.SUCCESS -> context.toast(
                                SYMR.strings.google_drive_sync_data_purged,
                                duration = 5000,
                            )
                            GoogleDriveSyncService.DeleteSyncDataStatus.ERROR -> context.toast(
                                SYMR.strings.google_drive_sync_data_purge_error,
                                duration = 10000,
                            )
                        }
                    }
                },
                onDismissRequest = { pendingPurge = null },
            )
        }

        val title = stringResource(SYMR.strings.pref_google_drive_purge_sync_data)
        return Preference.PreferenceItem.CustomPreference(title = title) {
            TextButton(
                modifier = Modifier
                    .highlightBackground(LocalPreferenceHighlighted.current)
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                onClick = {
                    // Bind the confirmation to the account selected when the dialog opens.
                    try {
                        pendingPurge = GoogleDriveSyncService(context)
                    } catch (_: Exception) {
                        context.toast(SYMR.strings.google_drive_sync_data_purge_error)
                    }
                },
            ) {
                Icon(Icons.Outlined.Delete, contentDescription = null)
                Text(title, modifier = Modifier.padding(start = 8.dp))
            }
        }
    }

    @Composable
    private fun PurgeConfirmationDialog(
        onConfirm: () -> Unit,
        onDismissRequest: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = { Text(text = stringResource(SYMR.strings.pref_purge_confirmation_title)) },
            text = { Text(text = stringResource(SYMR.strings.pref_purge_confirmation_message)) },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirm,
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
            },
        )
    }

    @Composable
    private fun getSelfHostPreferences(syncPreferences: SyncPreferences): List<Preference.PreferenceItem<out Any, out Any>> {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        fun saveApiKey(value: String) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { syncPreferences.clientAPIKey().set(value) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    context.toast(SYMR.strings.sync_credential_save_failed)
                }
            }
        }
        val qrScanLauncher = rememberLauncherForActivityResult(ScanContract()) {
            it.contents?.takeIf(String::isNotEmpty)?.let(::saveApiKey)
        }
        val scanOptions = remember {
            ScanOptions().apply {
                setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                setOrientationLocked(false)
                setPrompt(SYMR.strings.scan_qr_code.getString(context))
                addExtra(Intents.Scan.SCAN_TYPE, Intents.Scan.MIXED_SCAN)
            }
        }

        return listOf(
            Preference.PreferenceItem.EditTextPreference(
                preference = syncPreferences.clientHost(),
                title = stringResource(SYMR.strings.pref_sync_host),
                subtitle = stringResource(SYMR.strings.pref_sync_host_summ),
                onValueChanged = { newValue ->
                    scope.launch {
                        // Trim spaces at the beginning and end, then remove trailing slash if present
                        val trimmedValue = newValue.trim()
                        val modifiedValue = trimmedValue.trimEnd { it == '/' }
                        syncPreferences.clientHost().set(modifiedValue)
                    }
                    true
                },
            ),
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(SYMR.strings.pref_sync_api_key),
            ) {
                var dialogOpen by remember { mutableStateOf(false) }
                if (dialogOpen) {
                    PasswordDialog(
                        onDismissRequest = { dialogOpen = false },
                        onReturnPassword = { value ->
                            dialogOpen = false
                            saveApiKey(value)
                        },
                        title = SYMR.strings.pref_sync_api_key,
                        saveInput = false,
                    )
                }
                TextPreferenceWidget(
                    title = stringResource(SYMR.strings.pref_sync_api_key),
                    subtitle = stringResource(SYMR.strings.pref_sync_secret_summary),
                    icon = null,
                    onPreferenceClick = { dialogOpen = true },
                    widget = {
                        IconButton(
                            onClick = { qrScanLauncher.launch(scanOptions) },
                            modifier = Modifier.padding(start = TrailingWidgetBuffer),
                        ) {
                            Icon(
                                Icons.Filled.QrCodeScanner,
                                contentDescription = stringResource(SYMR.strings.scan_qr_code),
                            )
                        }
                    },
                )
            },
        )
    }

    // KMK -->
    @Composable
    private fun getWebDavPreferences(syncPreferences: SyncPreferences): List<Preference.PreferenceItem<out Any, out Any>> {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current

        return listOf(
            Preference.PreferenceItem.EditTextPreference(
                preference = syncPreferences.webDavUrl(),
                title = stringResource(KMR.strings.pref_webdav_url),
                subtitle = stringResource(KMR.strings.pref_webdav_url_summ),
                onValueChanged = { newValue ->
                    scope.launch {
                        syncPreferences.webDavUrl().set(newValue.trim())
                    }
                    true
                },
            ),
            Preference.PreferenceItem.EditTextPreference(
                preference = syncPreferences.webDavUsername(),
                title = stringResource(KMR.strings.pref_webdav_username),
                subtitle = stringResource(KMR.strings.pref_webdav_username_summ),
                onValueChanged = { newValue ->
                    scope.launch {
                        syncPreferences.webDavUsername().set(newValue.trim())
                    }
                    true
                },
            ),
            run {
                var dialogOpen by remember { mutableStateOf(false) }
                if (dialogOpen) {
                    PasswordDialog(
                        onDismissRequest = { dialogOpen = false },
                        onReturnPassword = { password ->
                            dialogOpen = false
                            scope.launch {
                                try {
                                    withContext(Dispatchers.IO) {
                                        syncPreferences.webDavPassword().set(password.replace("\n", ""))
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    context.toast(SYMR.strings.sync_credential_save_failed)
                                }
                            }
                        },
                        title = KMR.strings.pref_webdav_password,
                        saveInput = false,
                    )
                }
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.pref_webdav_password),
                    subtitle = stringResource(SYMR.strings.pref_sync_secret_summary),
                    onClick = {
                        dialogOpen = true
                    },
                )
            },
            Preference.PreferenceItem.EditTextPreference(
                preference = syncPreferences.webDavFolder(),
                title = stringResource(KMR.strings.pref_webdav_folder),
                subtitle = stringResource(KMR.strings.pref_webdav_folder_summ),
                onValueChanged = { newValue ->
                    scope.launch {
                        syncPreferences.webDavFolder().set(newValue.trim())
                    }
                    true
                },
            ),
        )
    }
    // KMK <--

    @Composable
    private fun manualSyncAction(): () -> Unit {
        val context = LocalContext.current
        // KMK -->
        return {
            SyncDataJob.startNow(context, manual = true) {
                context.toast(SYMR.strings.sync_in_progress)
            }
        }
        // KMK <--
    }

    @Composable
    private fun getSyncNowPref(includeManualSync: Boolean): Preference.PreferenceGroup {
        val syncNow = manualSyncAction()
        val options = getSyncOptionsPref()
        val items = if (includeManualSync) {
            persistentListOf(
                options,
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(SYMR.strings.pref_sync_now),
                    subtitle = stringResource(SYMR.strings.pref_sync_now_subtitle),
                    onClick = syncNow,
                ),
            )
        } else {
            persistentListOf(options)
        }
        return Preference.PreferenceGroup(
            title = stringResource(SYMR.strings.pref_sync_now_group_title),
            preferenceItems = items,
        )
    }

    @Composable
    private fun getSyncOptionsPref(): Preference.PreferenceItem.TextPreference {
        val navigator = LocalNavigator.currentOrThrow
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.pref_sync_options),
            subtitle = stringResource(SYMR.strings.pref_sync_options_summ),
            onClick = { navigator.push(SyncTriggerOptionsScreen()) },
        )
    }

    @Composable
    private fun getAutomaticSyncGroup(syncPreferences: SyncPreferences): Preference.PreferenceGroup {
        val context = LocalContext.current
        val syncIntervalPref = syncPreferences.syncInterval()
        val lastSync by syncPreferences.lastSyncTimestamp().collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(SYMR.strings.pref_sync_automatic_category),
            preferenceItems = persistentListOf(
                Preference.PreferenceItem.ListPreference(
                    preference = syncIntervalPref,
                    entries = persistentMapOf(
                        0 to stringResource(MR.strings.off),
                        30 to stringResource(SYMR.strings.update_30min),
                        60 to stringResource(SYMR.strings.update_1hour),
                        180 to stringResource(SYMR.strings.update_3hour),
                        360 to stringResource(MR.strings.update_6hour),
                        720 to stringResource(MR.strings.update_12hour),
                        1440 to stringResource(MR.strings.update_24hour),
                        2880 to stringResource(MR.strings.update_48hour),
                        10080 to stringResource(MR.strings.update_weekly),
                    ),
                    title = stringResource(SYMR.strings.pref_sync_interval),
                    onValueChanged = {
                        SyncDataJob.setupTask(context, prefInterval = it)
                        true
                    },
                ),
                // KMK -->
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(KMR.strings.takimi_last_sync_title),
                    subtitle = if (lastSync > 0L) relativeTimeSpanString(lastSync) else stringResource(KMR.strings.takimi_sync_not_completed),
                ),
                // KMK <--
                Preference.PreferenceItem.SwitchPreference(
                    preference = syncPreferences.showSyncingProgressBanner(),
                    title = stringResource(KMR.strings.pref_show_syncing_progress_banner),
                ),
            ),
        )
    }
    // SY <--
}
