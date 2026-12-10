package eu.kanade.presentation.more.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import eu.kanade.presentation.more.rememberRadarHealthNow
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.presentation.util.toDurationString
import eu.kanade.tachiyomi.ui.library.TakimiReleaseCalendarScreen
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.text.NumberFormat
import java.util.Locale
import kotlin.time.DurationUnit
import kotlin.time.toDuration

@Composable
fun StatsScreenContent(
    state: StatsScreenState.Success,
    paddingValues: PaddingValues,
    section: Int,
) {
    val overviewScroll = rememberLazyListState()
    val readingScroll = rememberLazyListState()
    val sourcesScroll = rememberLazyListState()
    var readingPeriod by rememberSaveable { mutableIntStateOf(7) }
    val analytics = state.takimiAnalytics
    val sourceHealth = if (section == 2 && analytics != null) {
        val healthEntries by RadarSourceHealth.entries.collectAsState()
        val now = rememberRadarHealthNow(healthEntries)
        remember(analytics.sourceHealth, healthEntries, now) {
            analytics.sourceHealth.map { it.withHealth(healthEntries[it.sourceId], now) }
                .sortedWith(
                    compareByDescending<StatsData.SourceHealthItem> { it.inCooldown }
                        .thenByDescending { it.mangaCount }
                        .thenBy { it.healthScore },
                )
                .take(8)
        }
    } else {
        emptyList()
    }
    val navigator = LocalNavigator.current
    val numberFormat = remember { NumberFormat.getIntegerInstance() }
    fun number(value: Int): String = numberFormat.format(value)
    val context = LocalContext.current
    val none = stringResource(MR.strings.none)
    val duration = remember(state.overview.totalReadDuration, context, none) {
        state.overview.totalReadDuration.toDuration(DurationUnit.MILLISECONDS)
            .toDurationString(context, fallback = none)
    }

    key(section) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(horizontal = 16.dp),
            state = when (section) {
                1 -> readingScroll
                2 -> sourcesScroll
                else -> overviewScroll
            },
            contentPadding = PaddingValues(
                top = paddingValues.calculateTopPadding() + 12.dp,
                bottom = paddingValues.calculateBottomPadding() + 20.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (section) {
                0 -> {
                    item(key = "hero") {
                        StatsPanel("Всего прочитано", featured = true) {
                            Text(
                                text = number(state.chapters.readChapterCount),
                                style = MaterialTheme.typography.displaySmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                            val total = state.chapters.totalChapterCount
                            val fraction = if (total > 0) (state.chapters.readChapterCount.toFloat() / total).coerceIn(0f, 1f) else 0f
                            LinearProgressIndicator(
                                progress = { fraction },
                                modifier = Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp)),
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                trackColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.14f),
                            )
                            Text("Из ${number(total)} глав • ${(fraction * 100).toInt()}%", style = MaterialTheme.typography.bodyMedium)
                            Text(duration, style = MaterialTheme.typography.titleLarge)
                            Text("Общее время чтения", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    item(key = "library") {
                        StatsPanel("Библиотека") {
                            MetricPair(number(state.overview.libraryMangaCount), stringResource(MR.strings.in_library), number(state.overview.completedMangaCount), stringResource(MR.strings.label_completed_titles))
                            MetricPair(number(state.titles.startedMangaCount), stringResource(MR.strings.label_started), number(state.titles.globalUpdateItemCount), stringResource(MR.strings.label_titles_in_global_update))
                            MetricPair(number(state.titles.localMangaCount), stringResource(MR.strings.label_local), number(state.chapters.downloadCount), stringResource(MR.strings.label_downloaded))
                        }
                    }
                    item(key = "trackers") {
                        StatsPanel("Трекеры") {
                            val mean = if (state.trackers.trackedTitleCount > 0 && !state.trackers.meanScore.isNaN()) {
                                "%.2f ★".format(Locale.ENGLISH, state.trackers.meanScore)
                            } else {
                                stringResource(MR.strings.not_applicable)
                            }
                            MetricPair(number(state.trackers.trackedTitleCount), stringResource(MR.strings.label_tracked_titles), mean, stringResource(MR.strings.label_mean_score))
                            MetricPair(number(state.trackers.trackerCount), stringResource(MR.strings.label_used))
                        }
                    }
                }
                1 -> {
                    if (analytics == null) {
                        item { Text("Нет данных об активности чтения", style = MaterialTheme.typography.bodyLarge) }
                    } else {
                        item(key = "periods") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    FilterChip(
                                        selected = readingPeriod == 7,
                                        onClick = { readingPeriod = 7 },
                                        label = { Text("7 дней") },
                                    )
                                    FilterChip(
                                        selected = readingPeriod == 30,
                                        onClick = { readingPeriod = 30 },
                                        label = { Text("30 дней") },
                                    )
                                }
                                val chapters = if (readingPeriod == 7) analytics.chaptersLast7Days else analytics.chaptersLast30Days
                                val readTime = if (readingPeriod == 7) analytics.readDurationLast7DaysMs else analytics.readDurationLast30DaysMs
                                StatsPanel("Время за чтением", featured = true) {
                                    Text(
                                        text = compactDuration(readTime),
                                        style = MaterialTheme.typography.displaySmall,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                    Text("Главы с сессиями: ${number(chapters)}", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "В среднем %.1f главы в день за %d дней".format(Locale.ENGLISH, chapters.toDouble() / readingPeriod, readingPeriod),
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                }
                            }
                        }
                        item(key = "activity") {
                            StatsPanel("Серия чтения") {
                                MetricPair("${analytics.currentStreakDays} дн.", "Текущая", "${analytics.longestStreakDays} дн.", "Рекорд")
                            }
                        }
                        if (analytics.heatmapDays.size == 84) {
                            item(key = "heatmap") { ReadingHeatmap(analytics.heatmapDays) }
                        }
                        item(key = "backlog") {
                            StatsPanel("Осталось прочитать") {
                                val hours = if (analytics.estimatedBacklogHours >= 10.0) "~${analytics.estimatedBacklogHours.toInt()} ч" else "~%.1f ч".format(Locale.ENGLISH, analytics.estimatedBacklogHours)
                                MetricPair(number(analytics.unreadChaptersBacklog), "Непрочитанные главы", hours, "Оценка времени")
                            }
                        }
                        if (analytics.topGenres.isNotEmpty()) {
                            item(key = "genres") { RankedPanel("Популярные жанры", "Начатые тайтлы", analytics.topGenres) }
                        }
                        if (analytics.topRatedGenres.isNotEmpty()) {
                            item(key = "rated_genres") {
                                StatsPanel("Жанры по личным оценкам") {
                                    analytics.topRatedGenres.forEach { genre ->
                                        BarRow(genre.genre, "%.1f ★ · %d".format(Locale.ENGLISH, genre.avgRating, genre.ratedCount), (genre.avgRating / 10.0).toFloat())
                                    }
                                }
                            }
                        }
                        item(key = "history_note") {
                            Text(
                                "Серии, периоды и карта учитывают записанные сессии всей истории, включая миграции. Старая история сохраняет суммарное время без точных дат. Главы с сессиями не обязательно дочитаны.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            OutlinedButton(
                                onClick = { navigator?.push(TakimiReleaseCalendarScreen) },
                                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            ) { Text("Календарь релизов") }
                        }
                    }
                }
                else -> {
                    if (analytics == null || (analytics.topSources.isEmpty() && analytics.topScanlators.isEmpty() && sourceHealth.isEmpty())) {
                        item { Text("Нет данных об источниках", style = MaterialTheme.typography.bodyLarge) }
                    }
                    if (analytics != null) {
                        if (analytics.topSources.isNotEmpty()) {
                            item(key = "sources") { RankedPanel("Источники", "Прочитанные главы", analytics.topSources) }
                        }
                        if (analytics.topScanlators.isNotEmpty()) {
                            item(key = "teams") {
                                RankedPanel(
                                    if (analytics.scanlatorsFromPins) "Закреплённые команды" else "Команды переводчиков",
                                    if (analytics.scanlatorsFromPins) "Количество закреплений" else "Прочитанные главы",
                                    analytics.topScanlators,
                                )
                            }
                        }
                        if (sourceHealth.isNotEmpty()) {
                            item(key = "health_header") {
                                Text("Состояние источников", style = MaterialTheme.typography.titleLarge)
                                Text("Условный индекс, не измеренная доступность в процентах", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                            }
                            items(sourceHealth.size, key = { index -> sourceHealth[index].sourceId }) { index ->
                                val source = sourceHealth[index]
                                val status = when {
                                    source.inCooldown -> "Локальная пауза Радара"
                                    source.consecutiveFailures > 0 -> "Сбои: ${source.consecutiveFailures}"
                                    source.radarAheadCount > 0 -> "Опережение Радара: ${source.radarAheadCount}"
                                    else -> "Нет зарегистрированных проблем"
                                }
                                StatsPanel(source.sourceName) {
                                    BarRow("${number(source.mangaCount)} тайтлов", "${source.healthScore}/100", source.healthScore / 100f)
                                    Text("${number(source.readChapters)} прочитанных глав • $status", style = MaterialTheme.typography.bodyMedium, color = if (source.inCooldown) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (source.lastReason.isNotBlank() && (source.inCooldown || source.consecutiveFailures > 0)) {
                                        Text(source.lastReason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
private fun StatsPanel(
    title: String,
    featured: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (featured) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
            contentColor = if (featured) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            content()
        }
    }
}

@Composable
private fun MetricPair(first: String, firstLabel: String, second: String? = null, secondLabel: String = "") {
    Row(horizontalArrangement = Arrangement.spacedBy(16.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(first, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(firstLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (second != null) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(second, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                Text(secondLabel, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun BarRow(label: String, value: String, fraction: Float) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        LinearProgressIndicator(
            progress = { fraction.coerceIn(0f, 1f) },
            modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(6.dp)),
        )
    }
}

@Composable
private fun RankedPanel(title: String, subtitle: String, entries: List<Pair<String, Int>>) {
    val max = (entries.maxOfOrNull { it.second } ?: 1).coerceAtLeast(1)
    StatsPanel(title) {
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        entries.forEach { (name, count) -> BarRow(name, count.toString(), count.toFloat() / max) }
    }
}

@Composable
private fun ReadingHeatmap(days: List<Int>) {
    StatsPanel("Карта активности · 12 недель") {
        Text("${days.count { it > 0 }} активных дней", style = MaterialTheme.typography.bodyMedium)
        val primary = MaterialTheme.colorScheme.primary
        val empty = MaterialTheme.colorScheme.surfaceVariant
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.fillMaxWidth()) {
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                listOf("Пн", "", "Ср", "", "Пт", "", "Вс").forEach {
                    Box(Modifier.height(16.dp), contentAlignment = Alignment.CenterStart) {
                        Text(it, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
            for (week in 0 until 12) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    for (day in 0 until 7) {
                        val count = days[week * 7 + day]
                        val color = when {
                            count < 0 -> Color.Transparent
                            count == 0 -> empty
                            count <= 2 -> primary.copy(alpha = 0.30f)
                            count <= 6 -> primary.copy(alpha = 0.58f)
                            count <= 14 -> primary.copy(alpha = 0.82f)
                            else -> primary
                        }
                        Box(Modifier.fillMaxWidth().height(16.dp).clip(RoundedCornerShape(3.dp)).background(color))
                    }
                }
            }
        }
        Text("Слева более ранние недели • насыщенность цвета = число глав с сессиями", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun compactDuration(ms: Long): String {
    val minutes = ms / 60_000L
    return if (minutes < 60) "$minutes мин" else "%.1f ч".format(Locale.ENGLISH, minutes / 60.0)
}
