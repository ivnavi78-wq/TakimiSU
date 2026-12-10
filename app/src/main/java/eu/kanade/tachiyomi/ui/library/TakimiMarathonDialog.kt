package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

private data class MarathonQueueRow(
    val mangaId: Long,
    val title: String,
    val unreadCount: Int,
)

@Composable
fun TakimiMarathonDialog(
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val autoNextPref = remember { prefStore.getBoolean(TakimiMarathonStore.AUTO_NEXT_ENABLED_PREF_KEY, true) }
    val autoNextEnabled by autoNextPref.changes().collectAsState(initial = autoNextPref.get())

    val queueIds by TakimiMarathonStore.queue.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Очередь, 1 = На вечер
    var eveningSlotMinutes by rememberSaveable { mutableIntStateOf(30) }
    var metaCache by remember { mutableStateOf(emptyMap<Long, MarathonQueueRow>()) }
    var avgMinPerCh by remember { mutableStateOf(3.5) }
    var eveningSuggestions by remember { mutableStateOf<List<TakimiV21Coordinator.EveningMarathonSuggestion>>(emptyList()) }
    var isOpening by remember { mutableStateOf(false) }
    var isLoadingMeta by remember { mutableStateOf(false) }

    LaunchedEffect(queueIds) {
        val missingIds = queueIds.filter { it !in metaCache }
        if (missingIds.isEmpty()) return@LaunchedEffect
        isLoadingMeta = true
        try {
            val (loaded, deadIds) = withIOContext {
                val libMap: Map<Long, LibraryManga> = runCatching {
                    Injekt.get<GetLibraryManga>().await().associateBy { it.manga.id }
                }.getOrDefault(emptyMap())
                val getManga = Injekt.get<GetManga>()
                val out = LinkedHashMap<Long, MarathonQueueRow>(missingIds.size)
                val dead = ArrayList<Long>()
                for (id in missingIds) {
                    val lm = libMap[id]
                    if (lm != null) {
                        out[id] = MarathonQueueRow(id, lm.manga.title, lm.unreadCount.toInt())
                    } else {
                        val m = getManga.await(id)
                        if (m != null && m.favorite) {
                            out[id] = MarathonQueueRow(id, m.title, 0)
                        } else {
                            dead.add(id)
                        }
                    }
                }
                out to dead
            }
            if (loaded.isNotEmpty()) {
                metaCache = metaCache + loaded
            }
            if (deadIds.isNotEmpty()) {
                deadIds.forEach { TakimiMarathonStore.remove(it) }
            }
        } finally {
            isLoadingMeta = false
        }
    }

    val queueRows = remember(queueIds, metaCache) {
        queueIds.mapNotNull { metaCache[it] }
    }

    LaunchedEffect(selectedTab, eveningSlotMinutes) {
        if (selectedTab == 1) {
            val (avg, list) = TakimiV21Coordinator.buildEveningSuggestions(eveningSlotMinutes)
            avgMinPerCh = avg
            eveningSuggestions = list
        }
    }

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Марафон (${queueIds.size})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        label = { Text("Очередь (${queueIds.size})") },
                    )
                    FilterChip(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        label = { Text("На вечер") },
                    )
                }

                if (selectedTab == 0) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Автопереход (3с) при автоскролле",
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f).padding(end = 8.dp),
                        )
                        Switch(
                            checked = autoNextEnabled,
                            onCheckedChange = { autoNextPref.set(it) },
                        )
                    }
                    HorizontalDivider()

                    if (queueRows.isEmpty() && isLoadingMeta && queueIds.isNotEmpty()) {
                        Text(
                            text = "Загружаю очередь...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (queueRows.isEmpty()) {
                        Text(
                            text = "Очередь пуста. Добавьте тайтлы чипом «+ Марафон» в карточке манги, через «Читать полку подряд» или во вкладке «На вечер».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        queueRows.forEachIndexed { idx, row ->
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 8.dp),
                                ) {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        Text(
                                            text = "${idx + 1}. ${row.title}",
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = if (row.unreadCount > 0) "Непрочитано: ${row.unreadCount} гл." else "Нет непрочитанных (проверит Мост)",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End,
                                    ) {
                                        IconButton(
                                            enabled = idx > 0,
                                            onClick = { TakimiMarathonStore.moveUp(row.mangaId) },
                                        ) {
                                            Icon(Icons.Outlined.ArrowUpward, contentDescription = "Вверх")
                                        }
                                        IconButton(
                                            enabled = idx < queueRows.lastIndex,
                                            onClick = { TakimiMarathonStore.moveDown(row.mangaId) },
                                        ) {
                                            Icon(Icons.Outlined.ArrowDownward, contentDescription = "Вниз")
                                        }
                                        IconButton(
                                            onClick = { TakimiMarathonStore.remove(row.mangaId) },
                                        ) {
                                            Icon(Icons.Outlined.Close, contentDescription = "Убрать")
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
                    Text(
                        text = "Ваш темп: ~%.1f мин/гл. Подберите тайтлы под свободное время:".format(Locale.ENGLISH, avgMinPerCh),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        listOf(15, 30, 60).forEach { mins ->
                            FilterChip(
                                selected = eveningSlotMinutes == mins,
                                onClick = { eveningSlotMinutes = mins },
                                label = { Text("$mins мин") },
                            )
                        }
                    }
                    if (eveningSuggestions.isEmpty()) {
                        Text(
                            text = "Нет тайтлов с непрочитанными главами.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                val added = TakimiMarathonStore.enqueueAll(eveningSuggestions.take(5).map { it.mangaId })
                                context.toast(if (added > 0) "В Марафон добавлено: $added" else "Подборка уже в очереди")
                                selectedTab = 0
                            },
                        ) {
                            Icon(Icons.Outlined.Add, contentDescription = null)
                            Text(" Добавить топ-5 в Марафон")
                        }
                        eveningSuggestions.forEach { sug ->
                            val alreadyIn = sug.mangaId in queueIds
                            Card(
                                modifier = Modifier.fillMaxWidth(),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = sug.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${sug.unreadCount} гл. (~${sug.estimatedMinutes} мин) • за слот: ~${sug.chaptersForSlot} гл.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            val added = TakimiMarathonStore.toggle(sug.mangaId)
                                            context.toast(if (added) "Добавлено в Марафон" else "Убрано из Марафона")
                                        },
                                    ) {
                                        Text(if (alreadyIn) "В очереди" else "+ Добавить")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        dismissButton = {
            Row {
                if (queueIds.isNotEmpty() && selectedTab == 0) {
                    TextButton(
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            TakimiMarathonStore.clear()
                            context.toast("Очередь очищена")
                        },
                    ) {
                        Text("Очистить")
                    }
                }
                TextButton(onClick = onDismissRequest) {
                    Text("Закрыть")
                }
            }
        },
        confirmButton = {
            if (queueIds.isNotEmpty()) {
                TextButton(
                    enabled = !isOpening,
                    onClick = {
                        isOpening = true
                        scope.launch {
                            var opened = false
                            for (id in queueIds) {
                                if (TakimiV21Coordinator.openNextUnreadChapterForManga(context, id)) {
                                    opened = true
                                    break
                                }
                            }
                            isOpening = false
                            if (opened) {
                                onDismissRequest()
                            } else {
                                context.toast("В очереди не осталось непрочитанных глав")
                            }
                        }
                    },
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null)
                    Text(" Читать")
                }
            }
        },
    )
}
