package eu.kanade.presentation.more.stats

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import eu.kanade.presentation.more.rememberRadarHealthNow
import eu.kanade.presentation.more.stats.data.StatsData
import eu.kanade.presentation.util.toDurationString
import eu.kanade.tachiyomi.ui.library.TakimiReleaseCalendarScreen
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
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
    // KMK -->
    readingPeriod: Int,
    onSelectPeriod: (Int) -> Unit,
    // KMK <--
) {
    val overviewScroll = rememberLazyListState()
    val readingScroll = rememberLazyListState()
    val sourcesScroll = rememberLazyListState()
    var detailsExpanded by rememberSaveable { mutableStateOf(false) }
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
    val locale = LocalConfiguration.current.locales[0]
    val numberFormat = remember(locale) { NumberFormat.getIntegerInstance(locale) }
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
                            StatsValueBar(fraction, height = 8.dp)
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
                            val period = analytics.readingPeriods.firstOrNull { it.days == readingPeriod }
                                ?: analytics.readingPeriods.firstOrNull()
                            if (period != null) {
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    ReadingPeriodSelector(period.days, onSelectPeriod)
                                    ReadingDashboard(period)
                                }
                            } else {
                                StatsPanel("Время за чтением") {
                                    Text("Данные по периодам недоступны", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (analytics.topGenres.isNotEmpty()) {
                            item(key = "preferences") {
                                StatsPanel("Предпочтения") {
                                    Text(
                                        "Популярные жанры среди начатых тайтлов · за всё время",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    // KMK -->
                                    analytics.topGenres.forEachIndexed { index, (genre, count) ->
                                        RankedStatRow(genre, number(count), rank = index + 1)
                                    }
                                    // KMK <--
                                }
                            }
                        }
                        item(key = "details_heading") {
                            androidx.compose.material3.FilledTonalButton(
                                onClick = { detailsExpanded = !detailsExpanded },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(if (detailsExpanded) "Свернуть расширенную статистику" else "Расширенная статистика")
                            }
                        }
                        if (detailsExpanded) {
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
                            if (analytics.topRatedGenres.isNotEmpty()) {
                                item(key = "rated_genres") {
                                    StatsPanel("Жанры по личным оценкам") {
                                        // KMK -->
                                        analytics.topRatedGenres.forEachIndexed { index, genre ->
                                            RankedStatRow(genre.genre, "%.1f ★ · %d".format(locale, genre.avgRating, genre.ratedCount), rank = index + 1)
                                        }
                                        // KMK <--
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
                                    // KMK -->
                                    RankedStatRow("${number(source.mangaCount)} тайтлов", "${source.healthScore}/100")
                                    // KMK <--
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

// KMK -->
@Composable
internal fun ReadingPeriodSelector(selectedDays: Int, onSelectPeriod: (Int) -> Unit) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        val periods = listOf(7 to "Неделя", 30 to "Месяц", 365 to "Год")
        val fontScale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth.value >= 270f * fontScale) {
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                periods.forEachIndexed { index, (days, label) ->
                    SegmentedButton(
                        selected = selectedDays == days,
                        onClick = { onSelectPeriod(days) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        shape = SegmentedButtonDefaults.itemShape(index, periods.size),
                        icon = {},
                    ) {
                        Text(label)
                    }
                }
            }
        } else {
            FlowRow(
                modifier = Modifier.fillMaxWidth().selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                periods.forEach { (days, label) ->
                    FilterChip(
                        selected = selectedDays == days,
                        onClick = { onSelectPeriod(days) },
                        label = { Text(label) },
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .widthIn(min = 80.dp * fontScale)
                            .semantics { role = Role.RadioButton },
                    )
                }
            }
        }
    }
}

@Composable
private fun ReadingDashboard(period: StatsData.ReadingPeriod) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            colors = CardDefaults.cardColors(containerColor = Color.Transparent),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Время за чтением", color = colors.primary, style = MaterialTheme.typography.titleMedium)
                    Text(
                        compactDuration(period.durationMs),
                        style = MaterialTheme.typography.displaySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        if (period.days == 365) "Последние 12 календарных месяцев" else "Последние ${period.days} дней",
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                ReadingActivityChart(period)
            }
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            if (maxWidth.value >= 240f * LocalDensity.current.fontScale) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    ReadingCountTile("Главы с сессиями", period.chapterCount, Modifier.weight(1f))
                    ReadingCountTile("Тайтлы с сессиями", period.titleCount, Modifier.weight(1f))
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReadingCountTile("Главы с сессиями", period.chapterCount, Modifier.fillMaxWidth())
                    ReadingCountTile("Тайтлы с сессиями", period.titleCount, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun ReadingActivityChart(period: StatsData.ReadingPeriod) {
    val buckets = period.activity
    if (buckets.isEmpty()) return
    val colors = MaterialTheme.colorScheme
    val maximum = buckets.maxOf { it.durationMs }
    if (maximum <= 0L) {
        Text("Нет записанных сессий за этот период", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        return
    }
    var selectedIndex by remember(buckets) { mutableIntStateOf(buckets.indexOfLast { it.durationMs > 0L }) }
    val context = LocalContext.current
    val durations = remember(buckets, context) {
        buckets.map { it.durationMs.toDuration(DurationUnit.MILLISECONDS).toDurationString(context, fallback = compactDuration(0L)) }
    }
    val selected = buckets[selectedIndex]
    val intervalLabel = stringResource(
        when (period.days) {
            30 -> KMR.strings.takimi_stats_chart_five_days
            365 -> KMR.strings.takimi_stats_chart_monthly
            else -> KMR.strings.takimi_stats_chart_daily
        },
    )
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(selected.label, style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant)
            Text(durations[selectedIndex], style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
        }
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val spacing = 4.dp
            val columnWidth = ((maxWidth - spacing * (buckets.size - 1)) / buckets.size)
                .coerceAtLeast(48.dp * density.fontScale.coerceAtLeast(1f))
            val scrollState = rememberScrollState()
            // Keep the most recent interval visible when switching periods, without resetting manual scrolling.
            LaunchedEffect(buckets, maxWidth, columnWidth, scrollState.maxValue) {
                scrollState.scrollTo(with(density) { ((columnWidth + spacing) * selectedIndex).roundToPx() })
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(scrollState).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(spacing),
                verticalAlignment = Alignment.Bottom,
            ) {
                buckets.forEachIndexed { index, bucket ->
                    val isSelected = index == selectedIndex
                    val fraction = (bucket.durationMs.toDouble() / maximum).toFloat().coerceIn(0f, 1f)
                    val description = "${bucket.label}: ${durations[index]}"
                    Column(
                        modifier = Modifier
                            .width(columnWidth)
                            .clip(MaterialTheme.shapes.small)
                            .background(if (isSelected) colors.surfaceContainerHigh else Color.Transparent)
                            .selectable(selected = isSelected, role = Role.RadioButton, onClick = { selectedIndex = index })
                            .semantics { contentDescription = description }
                            .padding(horizontal = 5.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Box(modifier = Modifier.fillMaxWidth().height(96.dp), contentAlignment = Alignment.BottomCenter) {
                            if (fraction > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .fillMaxHeight(fraction)
                                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                                        .background(if (isSelected) colors.primary else colors.primary.copy(alpha = 0.55f)),
                                )
                            }
                        }
                        Text(
                            text = bucket.label,
                            modifier = Modifier.clearAndSetSemantics {},
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        Text(intervalLabel, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
}
// KMK <--

@Composable
private fun ReadingCountTile(label: String, count: Int, modifier: Modifier) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(NumberFormat.getIntegerInstance().format(count), style = MaterialTheme.typography.headlineMedium)
            Text(label, style = MaterialTheme.typography.bodySmall)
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
            containerColor = if (featured) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
            contentColor = if (featured) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = if (featured) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.primary,
            )
            content()
        }
    }
}

@Composable
private fun MetricPair(first: String, firstLabel: String, second: String? = null, secondLabel: String = "") {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        if (second != null && maxWidth.value >= 240f * LocalDensity.current.fontScale) {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                StatMetric(first, firstLabel, Modifier.weight(1f))
                StatMetric(second, secondLabel, Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                StatMetric(first, firstLabel, Modifier.fillMaxWidth())
                if (second != null) {
                    StatMetric(second, secondLabel, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun StatMetric(value: String, label: String, modifier: Modifier) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(value, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

// KMK -->
@Composable
private fun RankedStatRow(label: String, value: String, rank: Int? = null) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 32.dp).semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (rank != null) {
            Text(
                text = rank.toString(),
                modifier = Modifier.widthIn(min = 20.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        BoxWithConstraints(modifier = Modifier.weight(1f)) {
            if (maxWidth.value >= 220f * LocalDensity.current.fontScale) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                    Text(value, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}
// KMK <--

@Composable
private fun StatsValueBar(fraction: Float, height: Dp = 6.dp) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(6.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        if (fraction > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(6.dp))
                    .background(MaterialTheme.colorScheme.primary),
            )
        }
    }
}

// KMK -->
@Composable
private fun RankedPanel(title: String, subtitle: String, entries: List<Pair<String, Int>>) {
    StatsPanel(title) {
        Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val numberFormat = remember { NumberFormat.getIntegerInstance() }
        val maximum = entries.maxOfOrNull { it.second }?.coerceAtLeast(1) ?: 1
        entries.forEachIndexed { index, (name, count) ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                RankedStatRow(name, numberFormat.format(count), rank = index + 1)
                StatsValueBar(count.toFloat() / maximum)
            }
        }
    }
}

@Composable
private fun ReadingHeatmap(days: List<Int>) {
    StatsPanel("Карта активности · 12 недель") {
        Text("${days.count { it > 0 }} активных дней", style = MaterialTheme.typography.bodyMedium)
        val primary = MaterialTheme.colorScheme.primary
        val empty = MaterialTheme.colorScheme.surfaceVariant
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val density = LocalDensity.current
            val cellHeight = with(density) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }.coerceAtLeast(16.dp)
            val labelsWidth = 24.dp * density.fontScale.coerceAtLeast(1f)
            val cellWidth = ((maxWidth - labelsWidth - 4.dp * 12) / 12).coerceAtLeast(12.dp)
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            ) {
                Column(modifier = Modifier.width(labelsWidth), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    listOf("Пн", "", "Ср", "", "Пт", "", "Вс").forEach {
                        Box(Modifier.height(cellHeight), contentAlignment = Alignment.CenterStart) {
                            Text(it, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                for (week in 0 until 12) {
                    Column(Modifier.width(cellWidth), verticalArrangement = Arrangement.spacedBy(3.dp)) {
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
                            Box(Modifier.fillMaxWidth().height(cellHeight).clip(RoundedCornerShape(3.dp)).background(color))
                        }
                    }
                }
            }
        }
        Text("Слева более ранние недели • насыщенность цвета = число глав с сессиями", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
// KMK <--

private fun compactDuration(ms: Long): String {
    val minutes = ms / 60_000L
    return when {
        ms in 1L..59_999L -> "< 1 мин"
        minutes < 60 -> "$minutes мин"
        else -> "%.1f ч".format(Locale.getDefault(), ms / 3_600_000.0)
    }
}
