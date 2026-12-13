package mihon.feature.migration.list.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import mihon.feature.migration.list.MigrationListScreenModel.Dialog.Progress
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MigrationProgressDialog(
    progress: Progress,
    onStop: () -> Unit,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    // KMK -->
    onCopyConflicts: () -> Unit = {},
    onNumbered: () -> Unit = {},
    // KMK <--
) {
    val finished = progress.currentTitle == null
    if (progress.total == 1) {
        Dialog(
            onDismissRequest = { if (finished) onDone() },
            properties = DialogProperties(usePlatformDefaultWidth = false),
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Surface(
                    shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    TransferContent(progress, onStop, onDone, onRetry, onCopyConflicts, onNumbered)
                }
            }
        }
    } else {
        BackHandler { if (finished) onDone() }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Box(Modifier.systemBarsPadding()) { TransferContent(progress, onStop, onDone, onRetry, onCopyConflicts, onNumbered) }
        }
    }
}

@Composable
private fun TransferContent(
    progress: Progress,
    onStop: () -> Unit,
    onDone: () -> Unit,
    onRetry: () -> Unit,
    // KMK -->
    onCopyConflicts: () -> Unit,
    onNumbered: () -> Unit,
    // KMK <--
) {
    val single = progress.total == 1
    val finished = progress.currentTitle == null
    var showFailures by rememberSaveable { mutableStateOf(false) }
    val rows = remember(progress.results, showFailures) {
        if (showFailures) progress.results.filter { !it.succeeded } else progress.results.takeLast(3).asReversed()
    }
    val completed = progress.results.size
    Column(
        modifier = (if (single) Modifier.fillMaxWidth() else Modifier.fillMaxSize()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            stringResource(if (progress.copying) KMR.strings.transfer_copy_title else KMR.strings.transfer_move_title),
            style = MaterialTheme.typography.headlineSmall,
        )
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f, fill = !single),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                Text(
                    stringResource(KMR.strings.transfer_processed, completed, progress.total),
                    style = MaterialTheme.typography.titleLarge,
                )
                LinearProgressIndicator(
                    progress = { completed.toFloat() / progress.total },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
                Text(
                    stringResource(
                        if (progress.copying) KMR.strings.transfer_copied else KMR.strings.transfer_moved,
                        completed - progress.failures,
                    ),
                )
                if (progress.failures > 0 && !single) {
                    TextButton(onClick = { showFailures = !showFailures }) {
                        Text(
                            if (showFailures) {
                                stringResource(KMR.strings.transfer_recent)
                            } else {
                                stringResource(KMR.strings.transfer_errors, progress.failures)
                            },
                        )
                    }
                }
            }
            if (progress.currentTitle != null) {
                item {
                    Surface(shape = MaterialTheme.shapes.large, color = Color.Transparent) {
                        Column(Modifier.fillMaxWidth().padding(16.dp)) {
                            Text(stringResource(KMR.strings.transfer_current), color = MaterialTheme.colorScheme.primary)
                            Text(progress.currentTitle, style = MaterialTheme.typography.titleMedium)
                            Text(progress.route, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            if (completed > 0) {
                if (!single) {
                    item { Text(stringResource(if (showFailures) KMR.strings.transfer_all_errors else KMR.strings.transfer_recent)) }
                }
                items(rows) { row ->
                    Surface(shape = MaterialTheme.shapes.medium, color = Color.Transparent) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            Text(
                                // KMK -->
                                when {
                                    row.stale -> stringResource(KMR.strings.transfer_review_changed)
                                    row.conflicts > 0 -> stringResource(KMR.strings.transfer_conflict, row.conflicts, row.unfinished)
                                    !row.succeeded -> stringResource(KMR.strings.transfer_error)
                                    progress.copying -> stringResource(KMR.strings.transfer_copy_ok)
                                    else -> stringResource(KMR.strings.transfer_move_ok)
                                },
                                // KMK <--
                                color = if (row.succeeded) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
            if (finished && completed < progress.total) {
                item { Text(stringResource(KMR.strings.transfer_unprocessed, progress.total - completed)) }
            }
        }
        if (finished) {
            // KMK -->
            val conflicts = progress.conflictIds().size
            if (conflicts > 0) {
                TextButton(onClick = onNumbered, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.transfer_by_number))
                }
                TextButton(onClick = onCopyConflicts, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.transfer_copy_conflicts, conflicts))
                }
            }
            if (progress.failures > 0) {
                TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.transfer_retry_failed))
                }
            }
            // KMK <--
            Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) { Text(stringResource(KMR.strings.transfer_done)) }
        } else if (!single && completed + 1 < progress.total) {
            TextButton(onClick = onStop, enabled = !progress.stopRequested, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (progress.stopRequested) KMR.strings.transfer_stopping else KMR.strings.transfer_stop))
            }
        }
    }
}
