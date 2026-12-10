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
import androidx.compose.material.icons.outlined.Refresh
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.LibraryUpdateLiveProgress
import eu.kanade.tachiyomi.data.library.libraryUpdateDeferredReasonLabel
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import kotlinx.coroutines.delay
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat

@Composable
internal fun LibraryUpdateDetailsDialog(onDismissRequest: () -> Unit) {
    val running by liveLibraryUpdate.running.collectAsState()
    var snapshot by remember { mutableStateOf(liveLibraryUpdate.snapshot()) }
    var confirmStop by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val sourceManager = remember { Injekt.get<SourceManager>() }
    LaunchedEffect(running) {
        snapshot = liveLibraryUpdate.snapshot()
        while (running) {
            delay(500L)
            snapshot = liveLibraryUpdate.snapshot()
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
                        text = "Обновление библиотеки",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.weight(1f),
                    )
                }
                val current = snapshot
                if (current == null) {
                    Text(
                        text = "Активного обновления глав нет. Итоги и причины ошибок доступны в диагностике, если сбор отчётов включён.",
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
                                canStop = running && current.phase == LibraryUpdateLiveProgress.Phase.CHAPTERS,
                                onStop = { confirmStop = true },
                            )
                        }
                        item(key = "sources_heading") {
                            Text("Активность источников", style = MaterialTheme.typography.titleLarge)
                        }
                        items(ordered, key = { it.id }) { source ->
                            val name = remember(source.id) { sourceManager.getOrStub(source.id).name }
                            UpdateSourceRow(name, source)
                        }
                    }
                }
            }
        }
    }

    if (confirmStop && running) {
        AlertDialog(
            onDismissRequest = { confirmStop = false },
            title = { Text("Остановить обновление?") },
            text = { Text("Уже полученные главы сохранятся. Оставшаяся очередь не будет продолжена автоматически с этого места.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmStop = false
                        LibraryUpdateJob.stop(context)
                    },
                ) { Text("Остановить", color = MaterialTheme.colorScheme.error) }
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
    canStop: Boolean,
    onStop: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val progress = updateFraction(current.processed, current.total)
    val fontScale = LocalDensity.current.fontScale
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.extraLarge,
        colors = CardDefaults.cardColors(containerColor = colors.surfaceContainer),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Refresh, contentDescription = null, tint = colors.primary)
                Text(
                    text = if (current.phase == LibraryUpdateLiveProgress.Phase.FINALIZING) {
                        "Завершение фоновой задачи"
                    } else {
                        "Обновление выполняется"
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
                UpdateMetric("Успешно", current.successful, colors.tertiary, Modifier.weight(1f))
                UpdateMetric("Ошибки", current.failed, colors.error, Modifier.weight(1f))
                UpdateMetric("Осталось", (current.total - current.processed).coerceAtLeast(0), colors.primary, Modifier.weight(1f))
            }
            Text(
                text = "В работе: ${current.active} · Отложено: ${current.deferred} · Пропущено: ${current.skipped}",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (canStop) {
                FilledTonalButton(
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onStop,
                ) { Text("Остановить обновление") }
            }
            val scopeLabel = when (current.selectionScope) {
                "all_library" -> "Вся библиотека"
                "selected_titles" -> "Выбранные тайтлы / умная полка"
                "category" -> "Категория"
                "library_categories" -> "Категории по настройкам"
                "group" -> "Группа"
                else -> null
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = if (current.automatic) "Автоматическое обновление" else "Ручное обновление",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                if (scopeLabel != null) {
                    Text("Область: $scopeLabel", style = MaterialTheme.typography.bodySmall)
                }
                if (current.librarySize != null && current.selectedScopeSize != null) {
                    Text(
                        text = "В библиотеке: ${current.librarySize} · Выбрано: ${current.selectedScopeSize} · В очереди: ${current.total}",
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
private fun UpdateProgressText(current: LibraryUpdateLiveProgress.Snapshot) {
    val number = NumberFormat.getIntegerInstance()
    Text(
        text = "${number.format(current.processed)} / ${number.format(current.total)}",
        style = MaterialTheme.typography.headlineSmall,
    )
    Text(
        text = "Обработано тайтлов",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Text(
        text = "Прошло ${elapsedText(current.elapsedMillis)}",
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
private fun UpdateSourceRow(name: String, source: LibraryUpdateLiveProgress.SourceSnapshot) {
    val colors = MaterialTheme.colorScheme
    val progress = updateFraction(source.processed, source.total)
    val indicatorColor = if (source.phase == LibraryUpdateLiveProgress.SourcePhase.FINISHED && source.failed == 0 && source.deferred == 0) {
        colors.tertiary
    } else {
        colors.primary
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
        val state = when (source.phase) {
            LibraryUpdateLiveProgress.SourcePhase.WAITING -> "Ожидает очереди"
            LibraryUpdateLiveProgress.SourcePhase.ACTIVE -> "В работе: ${source.active}"
            LibraryUpdateLiveProgress.SourcePhase.FINISHED -> "Обработка завершена"
        }
        Text(
            text = "${source.processed} из ${source.total} · $state",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Text(
            text = if (source.phase == LibraryUpdateLiveProgress.SourcePhase.WAITING) {
                "В очереди: ${elapsedText(source.queueWaitMillis)}"
            } else {
                "Обработка: ${elapsedText(source.elapsedMillis)} · Ожидание: ${elapsedText(source.queueWaitMillis)}"
            },
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        if (source.skipped > 0) {
            Text("Пропущено: ${source.skipped}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (source.failed > 0) {
            Text("Ошибки: ${source.failed}", color = colors.error, style = MaterialTheme.typography.bodySmall)
        }
        if (source.deferred > 0) {
            Text("Отложено: ${source.deferred}", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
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

private fun updateFraction(processed: Int, total: Int): Float = if (total > 0) {
    (processed.toFloat() / total).coerceIn(0f, 1f)
} else {
    0f
}

private fun elapsedText(millis: Long): String {
    val seconds = millis / 1_000L
    return "${seconds / 60} мин ${seconds % 60} с"
}
