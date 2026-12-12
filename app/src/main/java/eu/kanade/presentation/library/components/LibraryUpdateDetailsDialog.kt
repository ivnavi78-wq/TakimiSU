package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.screen.SettingsTakimiLibraryScreen
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateLiveProgress
import eu.kanade.tachiyomi.data.library.libraryUpdateDeferredReasonLabel
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import kotlinx.coroutines.delay
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat

// KMK -->
@Composable
internal fun LibraryUpdateDetailsDialog(onDismissRequest: () -> Unit) {
    val running by liveLibraryUpdate.running.collectAsStateWithLifecycle()
    val result by liveLibraryUpdate.result.collectAsStateWithLifecycle()
    var snapshot by remember { mutableStateOf(liveLibraryUpdate.snapshot() ?: liveLibraryUpdate.lastResult()?.snapshot) }
    var completion by remember { mutableStateOf(liveLibraryUpdate.lastResult()?.completion) }
    var confirmStop by remember { mutableStateOf(false) }
    var showFinished by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val navigator = LocalNavigator.currentOrThrow
    val sourceManager = remember { Injekt.get<SourceManager>() }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(running, result, owner) {
        confirmStop = false
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            do {
                val current = liveLibraryUpdate.snapshot()
                val latest = liveLibraryUpdate.lastResult()
                snapshot = current ?: latest?.snapshot
                completion = latest?.completion
                if (!running || current == null) break
                delay(500L)
            } while (true)
        }
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            Column {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = onDismissRequest) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(MR.strings.action_cancel))
                    }
                    Text(
                        text = stringResource(KMR.strings.takimi_update_title),
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                val current = snapshot
                if (current == null) {
                    Text(
                        text = stringResource(KMR.strings.takimi_update_no_result),
                        modifier = Modifier.padding(24.dp),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    val ordered = current.sources.sortedWith(
                        compareBy<LibraryUpdateLiveProgress.SourceSnapshot> {
                            when (it.phase) {
                                LibraryUpdateLiveProgress.SourcePhase.ACTIVE -> 0
                                LibraryUpdateLiveProgress.SourcePhase.WAITING -> 1
                                LibraryUpdateLiveProgress.SourcePhase.FINISHED -> 2
                            }
                        }.thenByDescending { it.total }.thenBy { it.id },
                    )
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().weight(1f),
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                    ) {
                        item(key = "overview") {
                            UpdateOverview(
                                current = current,
                                completion = completion,
                                canStop = running && current.phase == LibraryUpdateLiveProgress.Phase.CHAPTERS,
                                lastSource = current.sources.singleOrNull { it.processed < it.total }?.takeIf {
                                    running && current.sources.size > 1 && it.phase == LibraryUpdateLiveProgress.SourcePhase.ACTIVE
                                }?.let { source -> updateSourceName(source.id, sourceManager) },
                                onStop = { confirmStop = true },
                                onViewErrors = {
                                    onDismissRequest()
                                    navigator.push(LibraryUpdateErrorScreen())
                                },
                            )
                        }
                        val unfinished = ordered.filter { it.phase != LibraryUpdateLiveProgress.SourcePhase.FINISHED }
                        val finished = ordered.filter { it.phase == LibraryUpdateLiveProgress.SourcePhase.FINISHED }
                        item(key = "settings") {
                            TextButton(
                                onClick = {
                                    onDismissRequest()
                                    navigator.push(SettingsTakimiLibraryScreen)
                                },
                            ) { Text(stringResource(KMR.strings.takimi_update_settings)) }
                        }
                        if (unfinished.isNotEmpty()) {
                            item(key = "sources_heading") {
                                Text(
                                    stringResource(if (running) KMR.strings.takimi_update_sources_active else KMR.strings.takimi_update_sources_unfinished),
                                    style = MaterialTheme.typography.titleLarge,
                                )
                            }
                        }
                        items(unfinished, key = { it.id }) { source ->
                            val name = updateSourceName(source.id, sourceManager)
                            UpdateSourceRow(name, source, running)
                        }
                        if (finished.isNotEmpty()) {
                            item(key = "finished_sources_heading") {
                                val description = stringResource(if (showFinished) KMR.strings.backup_group_expanded else KMR.strings.backup_group_collapsed)
                                TextButton(onClick = { showFinished = !showFinished }, modifier = Modifier.fillMaxWidth().semantics { stateDescription = description }) {
                                    Text(
                                        stringResource(KMR.strings.takimi_update_sources_finished, finished.size),
                                        modifier = Modifier.weight(1f),
                                        textAlign = TextAlign.Start,
                                        style = MaterialTheme.typography.titleMedium,
                                    )
                                    Icon(if (showFinished) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                                }
                            }
                            if (showFinished) {
                                items(finished, key = { it.id }) { source ->
                                    val name = updateSourceName(source.id, sourceManager)
                                    UpdateSourceRow(name, source, running)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmStop && running) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text(stringResource(KMR.strings.takimi_update_confirm_stop)) },
            text = { Text(stringResource(KMR.strings.takimi_update_stop_hint)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStop = false
                        LibraryUpdateJob.stop(context)
                    },
                ) { Text(stringResource(KMR.strings.takimi_update_stop), color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmStop = false }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun UpdateOverview(
    current: LibraryUpdateLiveProgress.Snapshot,
    completion: LibraryUpdateLiveProgress.Completion?,
    canStop: Boolean,
    lastSource: String?,
    onStop: () -> Unit,
    onViewErrors: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val progress = updateFraction(current.processed, current.total)
    val fontScale = LocalDensity.current.fontScale
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.secondaryContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val statusIcon = when (completion) {
                    LibraryUpdateLiveProgress.Completion.COMPLETED -> Icons.Outlined.CheckCircle
                    LibraryUpdateLiveProgress.Completion.CANCELLED -> Icons.Outlined.StopCircle
                    LibraryUpdateLiveProgress.Completion.FAILED -> Icons.Outlined.ErrorOutline
                    null -> Icons.Outlined.Refresh
                }
                Icon(statusIcon, contentDescription = null, tint = if (completion == LibraryUpdateLiveProgress.Completion.FAILED) colors.error else colors.primary)
                Text(
                    text = when (completion) {
                        LibraryUpdateLiveProgress.Completion.COMPLETED -> stringResource(
                            if (current.failed > 0 || current.deferred > 0 || current.processed < current.total) {
                                KMR.strings.takimi_update_partial
                            } else {
                                KMR.strings.takimi_update_completed
                            },
                        )
                        LibraryUpdateLiveProgress.Completion.CANCELLED -> stringResource(KMR.strings.takimi_update_cancelled)
                        LibraryUpdateLiveProgress.Completion.FAILED -> stringResource(KMR.strings.takimi_update_failed)
                        null -> if (current.phase == LibraryUpdateLiveProgress.Phase.FINALIZING) {
                            stringResource(KMR.strings.takimi_update_finishing)
                        } else {
                            stringResource(KMR.strings.takimi_update_running)
                        }
                    },
                    color = colors.primary,
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            BoxWithConstraints {
                if (maxWidth >= 280.dp && fontScale <= 1.3f) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        UpdateProgressRing(progress)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            UpdateProgressText(current)
                        }
                    }
                } else {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        UpdateProgressRing(progress)
                        UpdateProgressText(current)
                    }
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                maxItemsInEachRow = if (fontScale > 1.3f) 1 else 3,
            ) {
                UpdateMetric(stringResource(KMR.strings.takimi_queue_success), current.successful, colors.tertiary, Modifier.weight(1f))
                UpdateMetric(stringResource(KMR.strings.takimi_queue_errors), current.failed, colors.error, Modifier.weight(1f))
                UpdateMetric(stringResource(KMR.strings.takimi_queue_left), (current.total - current.processed).coerceAtLeast(0), colors.primary, Modifier.weight(1f))
            }
            Text(
                text = stringResource(KMR.strings.takimi_queue_counts, current.active, current.deferred, current.skipped),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (current.deepSleepMillis >= 1000L) {
                Text(
                    text = stringResource(KMR.strings.takimi_queue_sleep, elapsedText(current.deepSleepMillis)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
            if (canStop && !current.automatic) {
                ManualUpdatePowerHint()
            }
            if (lastSource != null) {
                Text(stringResource(KMR.strings.takimi_update_single_source, lastSource), style = MaterialTheme.typography.titleSmall)
            }
            if (current.failed > 0) {
                TextButton(onClick = onViewErrors, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.takimi_update_view_errors), color = colors.error)
                }
            }
            if (canStop) {
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onStop,
                ) { Text(stringResource(KMR.strings.takimi_update_stop)) }
            }
            val scopeLabel = when (current.selectionScope) {
                "all_library" -> stringResource(KMR.strings.takimi_queue_all)
                "selected_titles" -> stringResource(KMR.strings.takimi_queue_selected)
                "category" -> stringResource(KMR.strings.takimi_queue_category)
                "library_categories" -> stringResource(KMR.strings.takimi_queue_categories)
                "group" -> stringResource(KMR.strings.takimi_queue_group)
                else -> null
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (current.automatic) stringResource(KMR.strings.takimi_queue_automatic) else stringResource(KMR.strings.takimi_queue_manual),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (scopeLabel != null) {
                    Text(scopeLabel, style = MaterialTheme.typography.bodySmall)
                }
                if (current.librarySize != null && current.selectedScopeSize != null) {
                    Text(
                        text = stringResource(KMR.strings.takimi_queue_total, current.librarySize, current.selectedScopeSize, current.total),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun UpdateProgressRing(progress: Float) {
    val ringSize = 112.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    Box(modifier = Modifier.size(ringSize), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(
            progress = { progress },
            modifier = Modifier.fillMaxSize(),
            strokeWidth = 9.dp,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        )
        Text(
            text = NumberFormat.getPercentInstance().format(progress.toDouble()),
            style = MaterialTheme.typography.headlineSmall,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun ManualUpdatePowerHint() {
    val context = LocalContext.current
    var saving by remember { mutableStateOf(false) }
    var available by remember { mutableStateOf(true) }
    androidx.lifecycle.compose.LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        saving = context.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == true
    }
    if (saving) {
        Text(stringResource(KMR.strings.takimi_queue_saver), style = MaterialTheme.typography.bodySmall)
        if (available) {
            TextButton(
                onClick = {
                    try {
                        context.startActivity(android.content.Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS))
                    } catch (_: android.content.ActivityNotFoundException) {
                        available = false
                    } catch (_: SecurityException) {
                        available = false
                    }
                },
            ) {
                Text(stringResource(KMR.strings.takimi_queue_saver_settings))
            }
        }
    }
}

@Composable
private fun UpdateProgressText(current: LibraryUpdateLiveProgress.Snapshot) {
    val number = NumberFormat.getIntegerInstance()
    Text(
        text = "${number.format(current.processed)} / ${number.format(current.total)}",
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        text = stringResource(KMR.strings.takimi_queue_processed),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = stringResource(KMR.strings.takimi_queue_elapsed, elapsedText(current.elapsedMillis)),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun UpdateMetric(label: String, value: Int, color: Color, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(NumberFormat.getIntegerInstance().format(value), style = MaterialTheme.typography.titleLarge, color = color)
            Text(label, style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun updateSourceName(id: Long, manager: SourceManager): String {
    manager.get(id)?.let { return it.name }
    val name by produceState<String?>(null, id, manager) {
        value = try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { manager.resolveSource(id).name }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }
    return name ?: stringResource(KMR.strings.migration_unavailable_source)
}

@Composable
private fun UpdateSourceRow(name: String, source: LibraryUpdateLiveProgress.SourceSnapshot, running: Boolean) {
    val colors = MaterialTheme.colorScheme
    val progress = updateFraction(source.processed, source.total)
    val indicatorColor = if (source.phase == LibraryUpdateLiveProgress.SourcePhase.FINISHED && source.failed == 0 && source.deferred == 0) {
        colors.tertiary
    } else {
        colors.primary
    }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(
                    text = NumberFormat.getPercentInstance().format(progress.toDouble()),
                    color = indicatorColor,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(6.dp),
                color = indicatorColor,
                trackColor = colors.surfaceContainerHighest,
            )
            val state = if (!running && source.phase != LibraryUpdateLiveProgress.SourcePhase.FINISHED) {
                stringResource(KMR.strings.takimi_update_source_unfinished)
            } else {
                when (source.phase) {
                    LibraryUpdateLiveProgress.SourcePhase.WAITING -> stringResource(KMR.strings.takimi_queue_waiting)
                    LibraryUpdateLiveProgress.SourcePhase.ACTIVE -> stringResource(
                        KMR.strings.takimi_update_remaining,
                        source.total - source.processed,
                        source.total,
                        source.active,
                    )
                    LibraryUpdateLiveProgress.SourcePhase.FINISHED -> stringResource(KMR.strings.takimi_update_completed)
                }
            }
            Text(
                text = if (running && source.phase == LibraryUpdateLiveProgress.SourcePhase.ACTIVE) state else stringResource(KMR.strings.takimi_queue_source_state, source.processed, source.total, state),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Text(
                text = if (source.phase == LibraryUpdateLiveProgress.SourcePhase.WAITING) {
                    stringResource(KMR.strings.takimi_queue_pending, elapsedText(source.queueWaitMillis))
                } else {
                    stringResource(KMR.strings.takimi_queue_times, elapsedText(source.elapsedMillis), elapsedText(source.queueWaitMillis))
                },
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            if (source.skipped > 0) {
                Text(stringResource(KMR.strings.takimi_queue_skipped, source.skipped), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (source.failed > 0) {
                val failures = listOfNotNull(
                    stringResource(KMR.strings.takimi_queue_failed, source.failed),
                    if (source.notFound > 0) stringResource(KMR.strings.takimi_queue_missing, source.notFound) else null,
                    if (source.timedOut > 0) stringResource(KMR.strings.takimi_queue_timeout, source.timedOut) else null,
                ).joinToString(" · ")
                Text(failures, color = colors.error, style = MaterialTheme.typography.bodySmall)
            }
            if (source.deferred > 0) {
                Text(stringResource(KMR.strings.takimi_queue_deferred, source.deferred), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                source.deferredReasons.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                    Text(
                        text = "${libraryUpdateDeferredReasonLabel(reason)}: $count",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

private fun updateFraction(processed: Int, total: Int): Float = if (total > 0) {
    (processed.toFloat() / total).coerceIn(0f, 1f)
} else {
    0f
}

@Composable
private fun elapsedText(millis: Long): String {
    val seconds = millis / 1_000L
    return stringResource(KMR.strings.takimi_queue_duration, seconds / 60, seconds % 60)
}
// KMK <--
