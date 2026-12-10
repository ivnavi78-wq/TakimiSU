package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.library.LibraryUpdateLiveProgress
import eu.kanade.tachiyomi.data.library.libraryUpdateDeferredReasonLabel
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import kotlinx.coroutines.delay
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
internal fun LibraryUpdateDetailsDialog(onDismissRequest: () -> Unit) {
    val running by liveLibraryUpdate.running.collectAsState()
    var snapshot by remember { mutableStateOf(liveLibraryUpdate.snapshot()) }
    val sourceManager = remember { Injekt.get<SourceManager>() }
    LaunchedEffect(running) {
        snapshot = liveLibraryUpdate.snapshot()
        while (running) {
            delay(500L)
            snapshot = liveLibraryUpdate.snapshot()
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Ход обновления библиотеки") },
        text = {
            val current = snapshot
            if (current == null) {
                Text("Активного обновления глав нет. Итоги и причины ошибок доступны в диагностике, если сбор отчётов включён.")
            } else {
                val ordered = current.sources.sortedWith(
                    compareBy<LibraryUpdateLiveProgress.SourceSnapshot> {
                        when (it.phase) {
                            LibraryUpdateLiveProgress.SourcePhase.ACTIVE -> 0
                            LibraryUpdateLiveProgress.SourcePhase.WAITING -> 1
                            LibraryUpdateLiveProgress.SourcePhase.FINISHED -> 2
                        }
                    }.thenByDescending { it.total - it.processed },
                )
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "overview") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        ) {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = if (current.automatic) "Автоматическое обновление" else "Ручное обновление",
                                    style = MaterialTheme.typography.labelLarge,
                                )
                                Text(
                                    text = "${current.processed} / ${current.total}",
                                    style = MaterialTheme.typography.headlineMedium,
                                )
                                Text(
                                    text = if (current.phase == LibraryUpdateLiveProgress.Phase.FINALIZING) {
                                        "Обработка очереди окончена. Завершение фоновой задачи."
                                    } else {
                                        "Обработано тайтлов, включая ошибки, пропуски и отложенные"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (current.total > 0) {
                                    LinearProgressIndicator(
                                        progress = { (current.processed.toFloat() / current.total).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                Text(
                                    text = "В работе: ${current.active} · Отложено: ${current.deferred}",
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    text = "Успешно: ${current.successful} · Ошибки: ${current.failed} · Пропущено: ${current.skipped}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (current.failed > 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                                )
                                val scopeLabel = when (current.selectionScope) {
                                    "all_library" -> "Вся библиотека"
                                    "selected_titles" -> "Выбранные тайтлы / умная полка"
                                    "category" -> "Категория"
                                    "library_categories" -> "Категории по настройкам"
                                    "group" -> "Группа"
                                    else -> null
                                }
                                if (scopeLabel != null) {
                                    Text("Область: $scopeLabel", style = MaterialTheme.typography.bodySmall)
                                }
                                if (current.librarySize != null && current.selectedScopeSize != null) {
                                    Text(
                                        text = "В библиотеке: ${current.librarySize} · Выбрано: ${current.selectedScopeSize} · В очереди: ${current.total}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Text(
                                    text = "Прошло с формирования очереди: ${elapsedText(current.elapsedMillis)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    item(key = "sources_heading") {
                        Text("Источники", style = MaterialTheme.typography.titleMedium)
                    }
                    items(ordered, key = { it.id }) { source ->
                        val name = remember(source.id) { sourceManager.getOrStub(source.id).name }
                        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(name, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    text = "${source.processed}/${source.total}",
                                    color = MaterialTheme.colorScheme.primary,
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                            LinearProgressIndicator(
                                progress = { if (source.total > 0) (source.processed.toFloat() / source.total).coerceIn(0f, 1f) else 0f },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Text(
                                text = when (source.phase) {
                                    LibraryUpdateLiveProgress.SourcePhase.WAITING -> "Ожидает очереди"
                                    LibraryUpdateLiveProgress.SourcePhase.ACTIVE -> "В работе: ${source.active} · ${elapsedText(source.elapsedMillis)}"
                                    LibraryUpdateLiveProgress.SourcePhase.FINISHED -> "Обработка источника окончена · ${elapsedText(source.elapsedMillis)}"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (source.failed > 0) {
                                Text(
                                    text = "Ошибки: ${source.failed}",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (source.deferred > 0) {
                                Text(
                                    text = "Отложено: ${source.deferred}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                source.deferredReasons.entries.sortedByDescending { it.value }.forEach { (reason, count) ->
                                    Text(
                                        text = "${libraryUpdateDeferredReasonLabel(reason)}: $count",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismissRequest) { Text("Закрыть") }
        },
    )
}

private fun elapsedText(millis: Long): String {
    val seconds = millis / 1_000L
    return "${seconds / 60} мин ${seconds % 60} с"
}
