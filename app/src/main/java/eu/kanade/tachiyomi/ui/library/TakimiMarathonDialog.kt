package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.runtime.mutableDoubleStateOf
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

private data class MarathonQueueRow(
    val title: String,
    val unreadCount: Int?,
)

@Composable
fun TakimiMarathonDialog(
    onDismissRequest: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val autoNextPref = remember { prefStore.getBoolean(TakimiMarathonStore.AUTO_NEXT_ENABLED_PREF_KEY, true) }
    val autoNextEnabled by autoNextPref.changes().collectAsState(initial = autoNextPref.get())

    val queueIds by TakimiMarathonStore.queue.collectAsState()
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Очередь, 1 = На вечер
    var eveningSlotMinutes by rememberSaveable { mutableIntStateOf(30) }
    var metaCache by remember { mutableStateOf(emptyMap<Long, MarathonQueueRow>()) }
    // KMK -->
    var avgMinPerCh by remember { mutableDoubleStateOf(3.5) }
    // KMK <--
    var eveningSuggestions by remember { mutableStateOf<List<TakimiV21Coordinator.EveningMarathonSuggestion>>(emptyList()) }
    var isOpening by remember { mutableStateOf(false) }
    var isLoadingMeta by remember { mutableStateOf(false) }

    // KMK -->
    var reviewed by remember { mutableStateOf<List<Long>?>(null) }
    val unavailable = stringResource(KMR.strings.takimi_marathon_unknown_count)
    fun edit(change: suspend () -> Boolean) {
        scope.launch {
            if (!change()) context.toast(KMR.strings.takimi_marathon_failed)
        }
    }
    LaunchedEffect(Unit) { withIOContext { TakimiMarathonStore.init(context) } }
    LaunchedEffect(queueIds) {
        val missingIds = queueIds.filter { it !in metaCache }
        if (missingIds.isEmpty()) return@LaunchedEffect
        isLoadingMeta = true
        try {
            val loaded = withIOContext {
                val library = Injekt.get<GetLibraryManga>().await().associateBy { it.manga.id }
                val getManga = Injekt.get<GetManga>()
                missingIds.mapNotNull { id ->
                    val entry = library[id]
                    val title = entry?.manga?.title ?: getManga.awaitStrict(id)?.title ?: return@mapNotNull null
                    id to MarathonQueueRow(title, entry?.unreadCount?.toInt())
                }.toMap()
            }
            metaCache = metaCache + loaded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            context.toast(unavailable)
        } finally {
            isLoadingMeta = false
        }
    }
    // KMK <--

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
                    .then(if (selectedTab == 0) Modifier else Modifier.verticalScroll(rememberScrollState())),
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

                    if (metaCache.isEmpty() && isLoadingMeta && queueIds.isNotEmpty()) {
                        Text(
                            text = "Загружаю очередь...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else if (queueIds.isEmpty()) {
                        Text(
                            text = "Очередь пуста. Добавьте тайтлы чипом «+ Марафон» в карточке манги, через «Читать полку подряд» или во вкладке «На вечер».",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        // KMK --> Keep missing rows editable. A failed lookup never removes queue entries.
                        LazyColumn(
                            modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            itemsIndexed(queueIds, key = { _, id -> id }) { idx, id ->
                                val title = metaCache[id]?.title ?: stringResource(KMR.strings.takimi_marathon_unknown, id)
                                val count = metaCache[id]?.unreadCount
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
                                                text = "${idx + 1}. $title",
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis,
                                            )
                                            Text(
                                                text = when {
                                                    count == null -> unavailable
                                                    count > 0 -> "Непрочитано: $count гл."
                                                    else -> "Нет непрочитанных (проверит Мост)"
                                                },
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
                                                onClick = { edit { TakimiMarathonStore.move(id, -1) } },
                                            ) {
                                                Icon(Icons.Outlined.ArrowUpward, contentDescription = "Вверх")
                                            }
                                            IconButton(
                                                enabled = idx < queueIds.lastIndex,
                                                onClick = { edit { TakimiMarathonStore.move(id, 1) } },
                                            ) {
                                                Icon(Icons.Outlined.ArrowDownward, contentDescription = "Вниз")
                                            }
                                            IconButton(
                                                onClick = { edit { TakimiMarathonStore.setQueued(id, false) } },
                                            ) {
                                                Icon(Icons.Outlined.Close, contentDescription = "Убрать")
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        // KMK <--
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
                                val suggestions = eveningSuggestions.take(5).map { it.mangaId }
                                scope.launch {
                                    val added = TakimiMarathonStore.enqueueAll(suggestions)
                                    if (added == null) {
                                        context.toast(KMR.strings.takimi_marathon_failed)
                                    } else {
                                        context.toast(if (added > 0) "В Марафон добавлено: $added" else "Подборка уже в очереди")
                                        selectedTab = 0
                                    }
                                }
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
                                            scope.launch {
                                                context.updateMarathon(sug.mangaId, !alreadyIn)
                                            }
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
                        onClick = { reviewed = queueIds },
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
                            val snapshot = queueIds
                            try {
                                fun canOpen() = lifecycle.currentState == Lifecycle.State.RESUMED &&
                                    TakimiMarathonStore.queue.value == snapshot
                                for (id in snapshot) {
                                    if (!canOpen()) return@launch
                                    if (TakimiV21Coordinator.openNextUnreadChapterForManga(context, id, ::canOpen)) {
                                        onDismissRequest()
                                        return@launch
                                    }
                                }
                                if (!canOpen()) return@launch
                                context.toast("В очереди не осталось непрочитанных глав")
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                context.toast(KMR.strings.takimi_marathon_open_failed)
                            } finally {
                                isOpening = false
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
    // KMK -->
    reviewed?.let { snapshot ->
        AlertDialog(
            onDismissRequest = { reviewed = null },
            title = { Text(stringResource(KMR.strings.takimi_marathon_confirm, snapshot.size)) },
            text = { Text(stringResource(KMR.strings.takimi_marathon_hint)) },
            dismissButton = {
                TextButton(onClick = { reviewed = null }) { Text(stringResource(KMR.strings.takimi_marathon_cancel)) }
            },
            confirmButton = {
                TextButton(
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    onClick = {
                        reviewed = null
                        scope.launch {
                            val saved = TakimiMarathonStore.clear(snapshot)
                            context.toast(if (saved) KMR.strings.takimi_marathon_cleared else KMR.strings.takimi_marathon_failed)
                        }
                    },
                ) { Text(stringResource(KMR.strings.takimi_marathon_clear)) }
            },
        )
    }
    // KMK <--
}

// KMK -->
internal suspend fun android.content.Context.updateMarathon(id: Long, add: Boolean) {
    val saved = TakimiMarathonStore.setQueued(id, add)
    toast(
        when {
            !saved -> KMR.strings.takimi_marathon_failed
            add -> KMR.strings.takimi_marathon_added
            else -> KMR.strings.takimi_marathon_removed
        },
    )
}
// KMK <--
