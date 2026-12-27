package eu.kanade.presentation.more.settings.screen.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.backup.BackupFileValidator
import eu.kanade.tachiyomi.data.backup.InvalidBackupPayload
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.LazyColumnWithAction
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

class RestoreBackupScreen(
    private val uri: String,
) : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val model = rememberScreenModel { RestoreBackupScreenModel(context.applicationContext, uri) }
        val state by model.state.collectAsStateWithLifecycle()
        val active by remember(context) { BackupRestoreJob.restoreWork(context) }.collectAsStateWithLifecycle(initialValue = null)
        val scope = rememberCoroutineScope()
        var submitting by remember { mutableStateOf(false) }

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.pref_restore_backup),
                    subtitle = state.fileName,
                    navigateUp = navigator::pop,
                    scrollBehavior = it,
                )
            },
        ) { contentPadding ->
            LazyColumnWithAction(
                contentPadding = contentPadding,
                // KMK -->
                actionLabel = stringResource(
                    when {
                        submitting -> KMR.strings.takimi_restore_preparing
                        active == true -> KMR.strings.takimi_restore_busy
                        else -> MR.strings.action_restore
                    },
                ),
                // KMK <--
                actionEnabled = active == false && !submitting && state.canRestore && state.options.canRestore(),
                onClickAction = {
                    if (!submitting) {
                        submitting = true
                        scope.launch {
                            try {
                                if (model.startRestore()) navigator.pop() else context.toast(MR.strings.restore_in_progress)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: SecurityException) {
                                context.toast(KMR.strings.takimi_restore_access_lost)
                            } catch (_: java.io.FileNotFoundException) {
                                context.toast(KMR.strings.takimi_restore_access_lost)
                            } catch (_: java.io.IOException) {
                                context.toast(KMR.strings.takimi_restore_read_error)
                            } catch (_: Exception) {
                                context.toast(MR.strings.unknown_error)
                            } finally {
                                submitting = false
                            }
                        }
                    }
                },
            ) {
                if (DeviceUtil.isMiui && DeviceUtil.isMiuiOptimizationDisabled()) {
                    item {
                        WarningBanner(MR.strings.restore_miui_warning)
                    }
                }

                if (state.validating) {
                    item {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(stringResource(KMR.strings.restore_checking))
                            LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 8.dp))
                        }
                    }
                }
                state.failure?.let { reason ->
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.errorContainer,
                        ) {
                            SelectionContainer {
                                Column(Modifier.padding(16.dp)) {
                                    Text(stringResource(reason), style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                }
                // KMK --> Show inherited omissions before the user starts writing to the library.
                val omitted = state.omittedFrozen
                if (state.canRestore && omitted != 0) {
                    item(key = "archive_notice") {
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.large,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                        ) {
                            Row(
                                Modifier.padding(16.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(Icons.Outlined.Warning, null)
                                Text(
                                    if (omitted == null) {
                                        stringResource(KMR.strings.takimi_restore_notice_unreadable)
                                    } else {
                                        stringResource(KMR.strings.takimi_restore_omitted_freeze, omitted)
                                    },
                                )
                            }
                        }
                    }
                }
                // KMK <--
                if (state.sources.isNotEmpty()) {
                    item(key = "sources") {
                        MissingComponents(stringResource(KMR.strings.restore_sources_count, state.sources.size), state.sources)
                    }
                }
                if (state.trackers.isNotEmpty()) {
                    item(key = "trackers") {
                        MissingComponents(stringResource(KMR.strings.restore_trackers_count, state.trackers.size), state.trackers)
                    }
                }
                if (state.canRestore) {
                    item {
                        val entries = RestoreOptions.options
                        Row(
                            Modifier.fillMaxWidth().padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(KMR.strings.restore_sections), Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                            Text(stringResource(KMR.strings.restore_count, entries.count { it.getter(state.options) }, entries.size))
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                            shape = MaterialTheme.shapes.large,
                            color = Color.Transparent,
                        ) {
                            Column {
                                entries.forEachIndexed { index, entry ->
                                    if (index > 0) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                                    val checked = entry.getter(state.options)
                                    Row(
                                        Modifier.fillMaxWidth().toggleable(
                                            value = checked,
                                            role = Role.Checkbox,
                                            onValueChange = { model.toggle(entry.setter, it) },
                                        ).heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Text(stringResource(entry.label))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MissingComponents(title: String, names: List<String>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val description = stringResource(if (expanded) KMR.strings.backup_group_expanded else KMR.strings.backup_group_collapsed)
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                    .semantics { stateDescription = description }
                    .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Warning, null)
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleMedium)
                    Text(stringResource(KMR.strings.restore_available), style = MaterialTheme.typography.bodySmall)
                }
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, null)
            }
            if (expanded) {
                SelectionContainer {
                    Text(names.joinToString("\n"), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
                }
            }
        }
    }
}

private class RestoreBackupScreenModel(
    private val context: Context,
    private val uri: String,
) : StateScreenModel<RestoreBackupScreenModel.State>(State()) {

    init {
        screenModelScope.launch(Dispatchers.IO) {
            val file = uri.toUri()
            val name = try {
                context.contentResolver.query(file, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                    val column = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (column >= 0 && it.moveToFirst()) it.getString(column) else null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: RuntimeException) {
                null
            }
            mutableState.update { it.copy(fileName = name?.takeIf(String::isNotBlank) ?: file.lastPathSegment?.substringAfterLast('/')) }
            validate(file)
        }
    }

    fun toggle(setter: (RestoreOptions, Boolean) -> RestoreOptions, enabled: Boolean) {
        mutableState.update {
            it.copy(
                options = setter(it.options, enabled),
            )
        }
    }

    suspend fun startRestore() =
        BackupRestoreJob.start(
            context = context,
            uri = uri.toUri(),
            options = state.value.options,
            // KMK -->
            expectedDigest = checkNotNull(state.value.payloadDigest),
            // KMK <--
        )

    private suspend fun validate(uri: Uri) {
        val coroutineContext = currentCoroutineContext()
        val results = try {
            BackupFileValidator(context).validate(uri) { coroutineContext.ensureActive() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failure = when (if (e is IllegalStateException) e.cause ?: e else e) {
                is SecurityException, is java.io.FileNotFoundException -> KMR.strings.takimi_restore_access_lost
                is InvalidBackupPayload, is java.util.zip.ZipException, is java.io.EOFException -> MR.strings.invalid_backup_file
                is java.io.IOException -> KMR.strings.takimi_restore_read_error
                else -> MR.strings.invalid_backup_file
            }
            mutableState.update { it.copy(validating = false, failure = failure) }
            return
        }
        mutableState.update {
            // KMK -->
            it.copy(
                validating = false,
                sources = results.missingSources,
                trackers = results.missingTrackers,
                omittedFrozen = results.omittedFrozen,
                payloadDigest = results.payloadDigest,
            )
            // KMK <--
        }
    }

    @Immutable
    data class State(
        val fileName: String? = null,
        val validating: Boolean = true,
        val failure: dev.icerock.moko.resources.StringResource? = null,
        val sources: List<String> = emptyList(),
        val trackers: List<String> = emptyList(),
        // KMK -->
        val omittedFrozen: Int? = 0,
        val payloadDigest: String? = null,
        // KMK <--
        val options: RestoreOptions = RestoreOptions(),
    ) {
        val canRestore: Boolean get() = !validating && failure == null
    }
}
