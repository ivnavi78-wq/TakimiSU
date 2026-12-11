package eu.kanade.tachiyomi.ui.download

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.download.model.Download
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
@Composable
internal fun QueueContent(sections: QueueSections, model: DownloadQueueScreenModel, modifier: Modifier) {
    val listState = rememberLazyListState()
    var dragOrder by remember(sections.waiting) { mutableStateOf<List<Download>?>(null) }
    val waiting = dragOrder ?: sections.waiting
    val drag = rememberReorderableLazyListState(listState) { from, to ->
        val current = dragOrder ?: sections.waiting
        val start = current.indexOfFirst { it.chapter.id == from.key }
        val end = current.indexOfFirst { it.chapter.id == to.key }
        if (start >= 0 && end >= 0) {
            dragOrder = current.toMutableList().apply { add(end, removeAt(start)) }
        }
    }
    LazyColumn(state = listState, modifier = modifier, contentPadding = PaddingValues(16.dp)) {
        item(key = "summary") {
            Text(
                stringResource(KMR.strings.queue_counts, sections.count, sections.sourceCount),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (sections.active.isNotEmpty()) {
            item(key = "active") { SectionTitle(stringResource(KMR.strings.queue_active_group), emphasized = true) }
            items(sections.active, key = { it.chapter.id }) { download ->
                QueueRow(download, model, active = true)
            }
        }
        if (sections.failed.isNotEmpty()) {
            item(key = "failed") { SectionTitle(stringResource(KMR.strings.queue_failed_group, sections.failed.size)) }
            items(sections.failed, key = { it.chapter.id }) { download ->
                QueueRow(download, model, active = false)
            }
        }
        if (waiting.isNotEmpty()) {
            item(key = "waiting") { SectionTitle(stringResource(KMR.strings.queue_waiting_group, waiting.size)) }
            items(waiting, key = { it.chapter.id }) { download ->
                ReorderableItem(drag, download.chapter.id) { dragging ->
                    QueueRow(
                        download,
                        model,
                        active = false,
                        dragging = dragging,
                        modifier = Modifier.longPressDraggableHandle(
                            onDragStopped = {
                                dragOrder?.let(model::applyDrag)
                                dragOrder = null
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SectionTitle(title: String, emphasized: Boolean = false) {
    Surface(
        modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
        color = if (emphasized) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.background,
        shape = RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp),
    ) {
        Text(
            title,
            modifier = Modifier.padding(horizontal = if (emphasized) 16.dp else 0.dp, vertical = 10.dp),
            style = MaterialTheme.typography.titleLarge,
        )
    }
}

@Composable
private fun QueueRow(
    download: Download,
    model: DownloadQueueScreenModel,
    active: Boolean,
    dragging: Boolean = false,
    modifier: Modifier = Modifier,
) {
    var menu by remember(download.chapter.id) { mutableStateOf(false) }
    Box {
        Surface(
            modifier = modifier.fillMaxWidth().clickable { menu = true },
            color = if (dragging) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val progress = if (active) {
                    val percent by download.progressFlow.collectAsState(initial = download.progress)
                    percent.coerceIn(0, 100)
                } else {
                    null
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(download.manga.title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (progress != null) Text("$progress%", style = MaterialTheme.typography.labelLarge)
                }
                Text(
                    "${download.source.name} · ${download.chapter.name}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (progress != null) {
                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                    // KMK -->
                    val pageList by download.pagesFlow.collectAsState()
                    pageList?.takeIf { it.isNotEmpty() }?.let { pages ->
                        Text("${download.downloadedImages}/${pages.size}", style = MaterialTheme.typography.labelSmall)
                    }
                    // KMK <--
                }
            }
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
            val close = { menu = false }
            QueueAction(stringResource(MR.strings.action_show_manga), close) { model.showManga(download) }
            QueueAction(stringResource(MR.strings.action_move_to_top), close) { model.move(download, false, true) }
            QueueAction(stringResource(MR.strings.action_move_to_bottom), close) { model.move(download, false, false) }
            QueueAction(stringResource(MR.strings.action_move_to_top_all_for_series), close) { model.move(download, true, true) }
            QueueAction(stringResource(MR.strings.action_move_to_bottom_all_for_series), close) { model.move(download, true, false) }
            HorizontalDivider()
            QueueAction(stringResource(MR.strings.action_cancel), close) { model.cancel(download, false) }
            QueueAction(stringResource(MR.strings.cancel_all_for_series), close) { model.cancel(download, true) }
        }
    }
}

@Composable
private fun QueueAction(label: String, close: () -> Unit, action: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = {
            close()
            action()
        },
    )
}
// KMK <--
