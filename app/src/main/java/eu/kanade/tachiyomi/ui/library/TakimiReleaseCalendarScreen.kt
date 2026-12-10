package eu.kanade.tachiyomi.ui.library

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Explore
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.presentation.core.components.material.Scaffold
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.ceil
import kotlin.math.roundToInt

object TakimiReleaseCalendarScreen : Screen() {
    @Suppress("unused")
    private fun readResolve(): Any = TakimiReleaseCalendarScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val prefStore = remember { Injekt.get<PreferenceStore>() }

        val smartWindowPref = remember {
            prefStore.getBoolean(TakimiUpdateAccelerator.SMART_WINDOW_ENABLED_KEY, false)
        }
        val smartWindowEnabled by smartWindowPref.changes().collectAsState(initial = smartWindowPref.get())

        var isLoading by remember { mutableStateOf(true) }
        var predictions by remember { mutableStateOf<List<MangaReleasePrediction>>(emptyList()) }
        var loadFailed by remember { mutableStateOf(false) }
        var selectedFilter by rememberSaveable { mutableIntStateOf(0) } // 0=Окно, 1=Скоро, 2=Просрочены, 3=Все

        fun reload() {
            isLoading = true
            loadFailed = false
            scope.launch {
                try {
                    predictions = TakimiReleasePredictor.computeAllOngoingPredictions()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    loadFailed = true
                } finally {
                    isLoading = false
                }
            }
        }

        LaunchedEffect(Unit) {
            reload()
        }

        val dueCount = remember(predictions) { predictions.count { it.bucket == ReleaseBucket.DUE_OR_TODAY } }
        val soonCount = remember(predictions) { predictions.count { it.bucket == ReleaseBucket.SOON_7_DAYS } }
        val overdueCount = remember(predictions) { predictions.count { it.bucket == ReleaseBucket.OVERDUE } }

        val filtered = remember(predictions, selectedFilter) {
            when (selectedFilter) {
                0 -> predictions.filter { it.bucket == ReleaseBucket.DUE_OR_TODAY }
                1 -> predictions.filter { it.bucket == ReleaseBucket.SOON_7_DAYS }
                2 -> predictions.filter { it.bucket == ReleaseBucket.OVERDUE }.sortedByDescending { it.overdueRatio }
                else -> predictions
            }
        }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = "Календарь релизов",
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                    actions = {
                        IconButton(enabled = !isLoading, onClick = { reload() }) {
                            Icon(Icons.Outlined.Refresh, contentDescription = "Пересчитать")
                        }
                    },
                )
            },
        ) { contentPadding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = contentPadding.calculateTopPadding() + 8.dp,
                    bottom = contentPadding.calculateBottomPadding() + 16.dp,
                    start = 16.dp,
                    end = 16.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                                    Text(
                                        text = "Умное окно обновления",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text(
                                        text = "При автоматическом глобальном обновлении учитывать предполагаемый график выхода глав. Нужен включённый интервал автообновления.",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                Switch(
                                    checked = smartWindowEnabled,
                                    onCheckedChange = { smartWindowPref.set(it) },
                                )
                            }
                            if (isLoading) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            } else if (loadFailed) {
                                Text(
                                    text = if (predictions.isEmpty()) {
                                        "Не удалось пересчитать прогноз. Повторите проверку."
                                    } else {
                                        "Не удалось пересчитать прогноз. Показаны предыдущие результаты."
                                    },
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            } else {
                                Text(
                                    text = "Проанализировано онгоингов: ${predictions.size}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                }

                item {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        FilterChip(
                            selected = selectedFilter == 0,
                            onClick = { selectedFilter = 0 },
                            label = { Text("Сегодня / окно ($dueCount)") },
                        )
                        FilterChip(
                            selected = selectedFilter == 1,
                            onClick = { selectedFilter = 1 },
                            label = { Text("Скоро 7 дн. ($soonCount)") },
                        )
                        FilterChip(
                            selected = selectedFilter == 2,
                            onClick = { selectedFilter = 2 },
                            label = { Text("Пропали ($overdueCount)") },
                        )
                        FilterChip(
                            selected = selectedFilter == 3,
                            onClick = { selectedFilter = 3 },
                            label = { Text("Все (${predictions.size})") },
                        )
                    }
                }

                if (!isLoading && !loadFailed && filtered.isEmpty()) {
                    item {
                        Text(
                            text = "В этой категории пока пусто. Прогноз строится автоматически для онгоингов с 3+ датами выхода глав.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    }
                }

                items(filtered, key = { it.mangaId }) { item ->
                    ReleasePredictionCard(
                        item = item,
                        onOpenManga = { navigator.push(MangaScreen(item.mangaId)) },
                        onScanRadar = {
                            if (SourceRadar.batchState.value.isRunning) {
                                context.toast("Радар уже выполняет проверку")
                            } else {
                                SourceRadar.startBatchScanForMangaIds(listOf(item.mangaId))
                                context.toast("Радар проверяет: ${item.title}")
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReleasePredictionCard(
    item: MangaReleasePrediction,
    onOpenManga: () -> Unit,
    onScanRadar: () -> Unit,
) {
    val cycleDays = item.medianCycleDays.roundToInt().coerceAtLeast(1)
    val dow = TakimiReleasePredictor.formatDayOfWeekShort(item.typicalDayOfWeek)
    val scheduleText = buildString {
        append("Раз в ~$cycleDays дн.")
        if (dow.isNotEmpty()) append(" • $dow")
        append(" • ${item.stability.label}")
    }
    val statusText = when (item.bucket) {
        ReleaseBucket.OVERDUE -> {
            val daysAgo = ((System.currentTimeMillis() - item.lastReleaseMs) / 86_400_000L).coerceAtLeast(1L)
            "Пропал: $daysAgo дн. без глав (%.1fx цикла)".format(item.overdueRatio)
        }
        ReleaseBucket.DUE_OR_TODAY -> {
            if (item.daysUntilNext < -0.5) {
                "Окно открыто (задержка ~${(-item.daysUntilNext).roundToInt()} дн.)"
            } else {
                "Ожидается сегодня / скоро"
            }
        }
        ReleaseBucket.SOON_7_DAYS -> {
            val d = ceil(item.daysUntilNext).toInt().coerceAtLeast(1)
            if (d == 1) "Ожидается завтра" else "Ожидается через ~$d дн."
        }
        ReleaseBucket.LATER -> {
            val d = ceil(item.daysUntilNext).toInt().coerceAtLeast(1)
            "Примерно через $d дн."
        }
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenManga),
        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.sourceName} • $scheduleText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelMedium,
                color = if (item.bucket == ReleaseBucket.OVERDUE) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.primary
                },
            )
            if (item.bucket == ReleaseBucket.OVERDUE) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(onClick = onScanRadar) {
                        Icon(Icons.Outlined.Explore, contentDescription = null)
                        Text(" Проверить в Радаре")
                    }
                    TextButton(onClick = onOpenManga) {
                        Text("Открыть")
                    }
                }
            }
        }
    }
}
