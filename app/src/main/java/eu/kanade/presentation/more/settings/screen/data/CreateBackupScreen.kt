package eu.kanade.presentation.more.settings.screen.data

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Book
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.more.settings.screen.FrozenReviewDialog
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.collections.immutable.ImmutableList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
class CreateBackupScreen(private val reviewOnOpen: Boolean = false) : Screen() {
    // KMK <--

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { CreateBackupScreenModel() }
        val state by model.state.collectAsState()

        val active by remember(context) { BackupCreateJob.manualWork(context) }.collectAsState(initial = null)
        // KMK -->
        val frozen by TakimiLibraryAudit.frozenByMangaId.collectAsState()
        val pending = remember(frozen) { frozen.values.count { it.needsIdentityRepair } }
        var reviewFrozen by rememberSaveable { mutableStateOf(reviewOnOpen) }
        var reviewBeforeExport by rememberSaveable { mutableStateOf(false) }
        // KMK <--
        val scope = rememberCoroutineScope()
        var submitting by remember { mutableStateOf(false) }
        var picking by rememberSaveable { mutableStateOf(false) }
        val chooseBackupDir = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/*"),
        ) {
            picking = false
            val uri = it ?: return@rememberLauncherForActivityResult
            submitting = true
            scope.launch {
                try {
                    context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    if (model.createBackup(context, uri)) navigator.pop() else context.toast(MR.strings.backup_in_progress)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: SecurityException) {
                    context.toast(MR.strings.file_picker_uri_permission_unsupported)
                } catch (_: Exception) {
                    context.toast(MR.strings.unknown_error)
                } finally {
                    submitting = false
                }
            }
        }

        // KMK --> A notification opens the review only. Choosing a file still requires a manual backup request.
        fun chooseFile() {
            reviewFrozen = false
            reviewBeforeExport = false
            if (picking || submitting || active != false || !state.options.canCreate()) return
            picking = true
            try {
                chooseBackupDir.launch(BackupCreator.getFilename())
            } catch (_: ActivityNotFoundException) {
                picking = false
                context.toast(MR.strings.file_picker_error)
            }
        }

        if (reviewFrozen || reviewBeforeExport) {
            FrozenReviewDialog(
                onChooseFile = if (reviewBeforeExport) ::chooseFile else null,
                allowPartialBackup = state.options.libraryEntries,
                onClose = {
                    reviewFrozen = false
                    reviewBeforeExport = false
                },
            )
        }
        // KMK <--

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.pref_create_backup),
                    subtitle = stringResource(KMR.strings.backup_file_format),
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                )
            },
        ) { contentPadding ->
            LazyColumnWithAction(
                contentPadding = contentPadding,
                actionLabel = if (active == true) stringResource(MR.strings.backup_in_progress) else stringResource(KMR.strings.backup_choose_destination),
                actionEnabled = active == false && !picking && !submitting && state.options.canCreate(),
                // KMK -->
                onClickAction = {
                    if (state.options.appSettings && pending > 0) {
                        reviewBeforeExport = true
                    } else {
                        chooseFile()
                    }
                },
                // KMK <--
            ) {
                if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                    item {
                        WarningBanner(MR.strings.restore_miui_warning)
                    }
                }

                // KMK --> The writer independently validates the records again after the picker.
                if (state.options.appSettings && pending > 0) {
                    item(key = "review_freeze") {
                        Column(Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) {
                            Text(stringResource(KMR.strings.takimi_freeze_review_backup, pending))
                            TextButton(onClick = { reviewFrozen = true }, enabled = !submitting && active == false) {
                                Text(stringResource(KMR.strings.takimi_freeze_review))
                            }
                        }
                    }
                }
                // KMK <--
                item(key = "library") {
                    BackupGroup(
                        title = stringResource(MR.strings.label_library),
                        icon = Icons.Outlined.Book,
                        entries = BackupOptions.libraryOptions,
                        options = state.options,
                        onToggle = model::toggle,
                    )
                }
                item(key = "settings") {
                    BackupGroup(
                        title = stringResource(MR.strings.label_settings),
                        icon = Icons.Outlined.Settings,
                        entries = BackupOptions.settingsOptions,
                        options = state.options,
                        onToggle = model::toggle,
                    )
                    if (!state.options.appSettings) {
                        Text(
                            stringResource(KMR.strings.backup_omits_takimi_settings),
                            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (state.options.privateSettings && (state.options.appSettings || state.options.sourceSettings)) {
                        Text(
                            stringResource(KMR.strings.backup_includes_private_settings),
                            Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BackupGroup(
    title: String,
    icon: ImageVector,
    entries: ImmutableList<BackupOptions.Entry>,
    options: BackupOptions,
    onToggle: ((BackupOptions, Boolean) -> BackupOptions, Boolean) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(true) }
    val count = entries.count { it.enabled(options) && it.getter(options) }
    val expansionState = stringResource(if (expanded) KMR.strings.backup_group_expanded else KMR.strings.backup_group_collapsed)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = Color.Transparent,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = expansionState }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    stringResource(KMR.strings.backup_group_count, title, count, entries.size),
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (expanded) {
                entries.forEach { entry ->
                    val enabled = entry.enabled(options)
                    val checked = enabled && entry.getter(options)
                    HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    Row(
                        Modifier.fillMaxWidth().toggleable(
                            value = checked,
                            enabled = enabled,
                            role = Role.Checkbox,
                            onValueChange = { onToggle(entry.setter, it) },
                        ).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = checked, onCheckedChange = null, enabled = enabled)
                        Text(
                            stringResource(entry.label),
                            color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private class CreateBackupScreenModel : StateScreenModel<CreateBackupScreenModel.State>(State()) {

    fun toggle(setter: (BackupOptions, Boolean) -> BackupOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    suspend fun createBackup(context: Context, uri: Uri) = BackupCreateJob.startNow(context, uri, state.value.options)

    @Immutable
    data class State(
        val options: BackupOptions = BackupOptions(),
    )
}
