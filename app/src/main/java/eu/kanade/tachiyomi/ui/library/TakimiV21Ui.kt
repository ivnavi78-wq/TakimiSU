package eu.kanade.tachiyomi.ui.library

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import eu.kanade.tachiyomi.ui.manga.ChapterList
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.manga.RadarMatch
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.PageBookmarkEntry
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CategoryRuleEditorDialog(
    category: Category,
    onDismiss: () -> Unit,
    onSaved: (String) -> Unit = {},
) {
    val existing = remember(category.id) { TakimiCategoryRuleEngine.getRule(category.id) }

    var enabled by remember(category.id) { mutableStateOf(existing?.enabled ?: true) }
    var includeTags by remember(category.id) { mutableStateOf(existing?.includeTags ?: emptyList()) }
    var excludeTags by remember(category.id) { mutableStateOf(existing?.excludeTags ?: emptyList()) }
    var sourceKeywordsText by remember(category.id) {
        mutableStateOf(existing?.includeSourceKeywords?.joinToString(", ").orEmpty())
    }
    var statusFilter by remember(category.id) {
        mutableStateOf(existing?.statusFilter ?: CategoryRuleStatusFilter.ANY)
    }
    var minRating by remember(category.id) { mutableIntStateOf(existing?.minRating ?: 0) }
    var exclusive by remember(category.id) { mutableStateOf(existing?.exclusive ?: false) }
    var applyOnAdd by remember(category.id) { mutableStateOf(existing?.applyOnAdd ?: true) }
    var applyOnBulkSort by remember(category.id) { mutableStateOf(existing?.applyOnBulkSort ?: true) }
    var useSynonyms by remember(category.id) { mutableStateOf(existing?.useSynonyms ?: true) }

    var tagSearch by remember { mutableStateOf("") }
    var customExcludeText by remember(category.id) {
        mutableStateOf(existing?.excludeTags?.joinToString(", ").orEmpty())
    }
    var libraryTags by remember { mutableStateOf<List<Pair<String, Int>>>(emptyList()) }

    LaunchedEffect(Unit) {
        libraryTags = TakimiV21Coordinator.collectLibraryTagsWithCounts()
    }

    val filteredLibTags = remember(libraryTags, tagSearch) {
        val q = tagSearch.trim()
        val list = if (q.isEmpty()) libraryTags else libraryTags.filter { it.first.contains(q, ignoreCase = true) }
        list.take(36)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Автоправило: ${category.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 480.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Быстрые шаблоны", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    TakimiCategoryRuleEngine.BUILTIN_TEMPLATES.forEach { tpl ->
                        FilterChip(
                            selected = false,
                            onClick = {
                                includeTags = (includeTags + tpl.defaultTags).distinctBy { it.trim().lowercase() }
                                if (tpl.defaultSources.isNotEmpty()) {
                                    sourceKeywordsText = tpl.defaultSources.joinToString(", ")
                                }
                                statusFilter = tpl.statusFilter
                                exclusive = tpl.exclusive
                                enabled = true
                            },
                            label = { Text(tpl.displayName) },
                        )
                    }
                }

                RuleSwitchRow("Правило активно", enabled) { enabled = it }
                RuleSwitchRow("Эксклюзивная полка (убирать с остальных)", exclusive) { exclusive = it }
                RuleSwitchRow("Применять при добавлении тайтла", applyOnAdd) { applyOnAdd = it }
                RuleSwitchRow("Применять при массовой сортировке", applyOnBulkSort) { applyOnBulkSort = it }
                RuleSwitchRow("Авто-синонимы RU↔EN (выкл = строго точные теги)", useSynonyms) { useSynonyms = it }

                HorizontalDivider()

                Text(
                    text = "Теги (ИЛИ) — выбрано: ${includeTags.size}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                if (includeTags.isNotEmpty()) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        includeTags.forEach { tag ->
                            FilterChip(
                                selected = true,
                                onClick = { includeTags = includeTags.filterNot { it.equals(tag, ignoreCase = true) } },
                                label = { Text(tag) },
                                trailingIcon = {
                                    Icon(Icons.Outlined.Close, contentDescription = null)
                                },
                            )
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    OutlinedTextField(
                        value = tagSearch,
                        onValueChange = { tagSearch = it },
                        label = { Text("Поиск или свой тег") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        enabled = tagSearch.trim().isNotEmpty(),
                        onClick = {
                            val t = tagSearch.trim()
                            if (t.isNotEmpty() && includeTags.none { it.equals(t, ignoreCase = true) }) {
                                includeTags = includeTags + t
                            }
                            tagSearch = ""
                        },
                    ) {
                        Text("+ Добавить")
                    }
                }

                if (filteredLibTags.isNotEmpty()) {
                    Text(
                        text = "Теги из вашей библиотеки (тапните для выбора):",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        filteredLibTags.forEach { (tag, cnt) ->
                            val isSelected = includeTags.any { it.equals(tag, ignoreCase = true) }
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    includeTags = if (isSelected) {
                                        includeTags.filterNot { it.equals(tag, ignoreCase = true) }
                                    } else {
                                        includeTags + tag
                                    }
                                },
                                label = { Text("$tag ($cnt)") },
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = customExcludeText,
                    onValueChange = {
                        customExcludeText = it
                        excludeTags = it.split(",").mapNotNull { s -> s.trim().takeIf(String::isNotEmpty) }
                    },
                    label = { Text("Исключить теги (через запятую)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = sourceKeywordsText,
                    onValueChange = { sourceKeywordsText = it },
                    label = { Text("Источники (ИЛИ — сработает и без тегов)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                Text("Статус тайтла", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(
                        CategoryRuleStatusFilter.ANY to "Любой",
                        CategoryRuleStatusFilter.ONGOING to "Онгоинг",
                        CategoryRuleStatusFilter.COMPLETED to "Завершён",
                        CategoryRuleStatusFilter.HIATUS to "Пауза",
                    ).forEach { (st, label) ->
                        FilterChip(
                            selected = statusFilter == st,
                            onClick = { statusFilter = st },
                            label = { Text(label) },
                        )
                    }
                }

                Text("Мин. ваша оценка ★", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0, 7, 8, 9, 10).forEach { r ->
                        FilterChip(
                            selected = minRating == r,
                            onClick = { minRating = r },
                            label = { Text(if (r == 0) "Любая" else "★$r+") },
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val srcKeywords = sourceKeywordsText.split(",").mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    val excTags = customExcludeText.split(",").mapNotNull { it.trim().takeIf(String::isNotEmpty) }
                    TakimiCategoryRuleEngine.saveRule(
                        CategoryAutoRule(
                            categoryId = category.id,
                            enabled = enabled,
                            includeTags = includeTags,
                            excludeTags = excTags,
                            includeSourceKeywords = srcKeywords,
                            statusFilter = statusFilter,
                            minRating = minRating,
                            exclusive = exclusive,
                            applyOnAdd = applyOnAdd,
                            applyOnBulkSort = applyOnBulkSort,
                            useSynonyms = useSynonyms,
                        ),
                    )
                    onSaved("Правило для «${category.name}» сохранено")
                    onDismiss()
                },
            ) { Text("Сохранить") }
        },
        dismissButton = {
            Row {
                if (existing != null) {
                    TextButton(
                        onClick = {
                            TakimiCategoryRuleEngine.removeRule(category.id)
                            onSaved("Правило для «${category.name}» удалено")
                            onDismiss()
                        },
                    ) { Text("Удалить") }
                }
                TextButton(onClick = onDismiss) { Text("Отмена") }
            }
        },
    )
}

@Composable
private fun RuleSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = title, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun TakimiTagActionDialog(
    tag: String,
    onDismiss: () -> Unit,
    onCopy: () -> Unit,
) {
    val context = LocalContext.current
    var categories by remember { mutableStateOf<List<Category>>(emptyList()) }
    LaunchedEffect(Unit) {
        categories = runCatching { Injekt.get<GetCategories>().await() }
            .getOrDefault(emptyList())
            .filterNot(Category::isSystemCategory)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Тег: $tag") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Добавить тег в автоправило категории:",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (categories.isEmpty()) {
                    Text("Нет пользовательских категорий", style = MaterialTheme.typography.bodySmall)
                } else {
                    categories.forEach { cat ->
                        val existing = TakimiCategoryRuleEngine.getRule(cat.id)
                        val alreadyHas = existing?.includeTags?.any { it.equals(tag, ignoreCase = true) } == true
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    val base = existing ?: CategoryAutoRule(categoryId = cat.id, enabled = true)
                                    val nextTags = if (alreadyHas) {
                                        base.includeTags.filterNot { it.equals(tag, ignoreCase = true) }
                                    } else {
                                        base.includeTags + tag
                                    }
                                    TakimiCategoryRuleEngine.saveRule(base.copy(includeTags = nextTags, enabled = true))
                                    context.toast(
                                        if (alreadyHas) "Убрано из «${cat.name}»" else "Добавлено в правило «${cat.name}»",
                                    )
                                    onDismiss()
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(cat.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = if (alreadyHas) "✓ Есть" else "+ Добавить",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onCopy()
                    onDismiss()
                },
            ) { Text("Скопировать") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        },
    )
}

@Composable
fun TakimiLibraryDuplicatesDialog(
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()

    var items by remember { mutableStateOf(TakimiV21Coordinator.getCachedDuplicates().orEmpty()) }
    var loading by remember { mutableStateOf(TakimiV21Coordinator.getCachedDuplicates() == null) }
    var dismissedCount by remember { mutableIntStateOf(TakimiLibraryAudit.getDismissedDuplicatesCount()) }
    var merging by remember { mutableStateOf(false) }
    var mergeDone by remember { mutableIntStateOf(0) }
    var mergeTotal by remember { mutableIntStateOf(0) }
    var confirmBatchMerge by remember { mutableStateOf(false) }

    val checkedMap = remember { mutableStateMapOf<String, Boolean>() }

    fun syncCheckedDefaults(list: List<DuplicateDisplayItem>) {
        val validKeys = list.map { it.pairKey }.toSet()
        checkedMap.keys.toList().forEach { k ->
            if (k !in validKeys) checkedMap.remove(k)
        }
        list.forEach { item ->
            if (item.pairKey !in checkedMap) {
                // KMK -->
                checkedMap[item.pairKey] = item.pair.selectedByDefault
                // KMK <--
            }
        }
    }

    fun fmtCh(v: Double): String {
        if (v < 0.0) return "—"
        return if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(v)
    }

    fun statsLabel(count: Int, latest: Double, readCount: Int, maxRead: Double): String {
        val chPart = if (latest >= 0.0) "$count гл. (до #${fmtCh(latest)})" else "$count гл."
        val readPart = when {
            maxRead >= 0.0 && readCount > 0 -> "проч. $readCount (до #${fmtCh(maxRead)})"
            maxRead >= 0.0 -> "проч. до #${fmtCh(maxRead)}"
            else -> "не читалось"
        }
        return "$chPart • $readPart"
    }

    LaunchedEffect(Unit) {
        val cached = TakimiV21Coordinator.getCachedDuplicates()
        if (cached != null) {
            items = cached
            syncCheckedDefaults(cached)
            loading = false
            val pruned = runCatching { TakimiV21Coordinator.pruneCachedDuplicatesAgainstLibrary() }.getOrNull()
            if (pruned != null) {
                items = pruned
                syncCheckedDefaults(pruned)
            }
        } else {
            loading = true
            val found = runCatching { TakimiV21Coordinator.findLibraryDuplicates(forceRefresh = true) }.getOrDefault(emptyList())
            items = found
            syncCheckedDefaults(found)
            loading = false
        }
        dismissedCount = TakimiLibraryAudit.getDismissedDuplicatesCount()
    }

    val selectedItems = items.filter { checkedMap[it.pairKey] == true }

    if (confirmBatchMerge) {
        AlertDialog(
            onDismissRequest = { confirmBatchMerge = false },
            title = { Text("Авто-слияние (${selectedItems.size})") },
            text = {
                Text(
                    text = "Для каждой выбранной пары останется копия с большим количеством глав (отмечена ★). Прочитанные главы, Мост, история, категории и заметки перенесутся в неё, а дубль уберётся из библиотеки. Продолжить?",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmBatchMerge = false
                        val toProcess = selectedItems.toList()
                        if (toProcess.isEmpty()) return@TextButton
                        merging = true
                        mergeDone = 0
                        mergeTotal = toProcess.size
                        scope.launch {
                            var okCount = 0
                            for (item in toProcess) {
                                val ok = runCatching {
                                    TakimiV21Coordinator.mergeDuplicatePair(
                                        keepMangaId = item.recommendedKeepId,
                                        dropMangaId = item.recommendedDropId,
                                    )
                                }.getOrDefault(false)
                                if (ok) okCount++
                                mergeDone++
                            }
                            val updated = TakimiV21Coordinator.getCachedDuplicates().orEmpty()
                            items = updated
                            syncCheckedDefaults(updated)
                            merging = false
                            context.toast("Слито дублей: $okCount")
                        }
                    },
                ) { Text("Слить") }
            },
            dismissButton = {
                TextButton(onClick = { confirmBatchMerge = false }) { Text("Отмена") }
            },
        )
    }

    AlertDialog(
        onDismissRequest = {
            if (!merging) onDismiss()
        },
        title = { Text("Скрытые дубли в библиотеке (${items.size})") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (merging) {
                    val frac = if (mergeTotal > 0) mergeDone.toFloat() / mergeTotal.toFloat() else 0f
                    LinearProgressIndicator(
                        progress = { frac.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Text(
                        text = "Слияние дублей: $mergeDone / $mergeTotal...",
                        style = MaterialTheme.typography.bodySmall,
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        OutlinedButton(
                            onClick = {
                                loading = true
                                scope.launch {
                                    val found = runCatching {
                                        TakimiV21Coordinator.findLibraryDuplicates(forceRefresh = true)
                                    }.getOrDefault(emptyList())
                                    items = found
                                    syncCheckedDefaults(found)
                                    dismissedCount = TakimiLibraryAudit.getDismissedDuplicatesCount()
                                    loading = false
                                }
                            },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        ) {
                            Text("Пересканировать", style = MaterialTheme.typography.labelSmall)
                        }
                        if (items.size > 1) {
                            val allSelected = selectedItems.size == items.size
                            OutlinedButton(
                                onClick = {
                                    val next = !allSelected
                                    items.forEach { checkedMap[it.pairKey] = next }
                                },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    if (allSelected) "Снять все" else "Выбрать все",
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                    if (!loading && dismissedCount > 0) {
                        Text(
                            text = "Сбросить скрытые пары ($dismissedCount)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.secondary,
                            modifier = Modifier
                                .clickable {
                                    TakimiLibraryAudit.clearDismissedDuplicates()
                                    dismissedCount = 0
                                    loading = true
                                    scope.launch {
                                        val found = runCatching {
                                            TakimiV21Coordinator.findLibraryDuplicates(forceRefresh = true)
                                        }.getOrDefault(emptyList())
                                        items = found
                                        syncCheckedDefaults(found)
                                        loading = false
                                    }
                                }
                                .padding(vertical = 2.dp),
                        )
                    }
                }

                when {
                    loading -> Text("Сканирование библиотеки...", style = MaterialTheme.typography.bodySmall)
                    items.isEmpty() -> Text("Скрытых дублей на разных источниках не найдено.", style = MaterialTheme.typography.bodyMedium)
                    else -> items.forEach { item ->
                        val isChecked = checkedMap[item.pairKey] == true
                        val keepFirst = item.recommendedKeepFirst
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = isChecked,
                                    enabled = !merging,
                                    onCheckedChange = { checkedMap[item.pairKey] = it },
                                )
                                Text(
                                    text = item.pair.matchReason,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.weight(1f),
                                )
                            }

                            // First manga (tap opens card WITHOUT closing this dialog)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !merging) {
                                        navigator?.push(MangaScreen(item.pair.firstMangaId))
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "${if (keepFirst) "★ " else "• "}${item.pair.firstTitle} (${item.firstSourceName})",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (keepFirst) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = statsLabel(
                                        item.firstChapterCount,
                                        item.firstLatestChapter,
                                        item.firstReadCount,
                                        item.firstMaxReadChapter,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (keepFirst) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            // Second manga (tap opens card WITHOUT closing this dialog)
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !merging) {
                                        navigator?.push(MangaScreen(item.pair.secondMangaId))
                                    }
                                    .padding(horizontal = 4.dp, vertical = 2.dp),
                            ) {
                                Text(
                                    text = "${if (!keepFirst) "★ " else "• "}${item.pair.secondTitle} (${item.secondSourceName})",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = if (!keepFirst) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = statsLabel(
                                        item.secondChapterCount,
                                        item.secondLatestChapter,
                                        item.secondReadCount,
                                        item.secondMaxReadChapter,
                                    ),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (!keepFirst) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 2.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                                    modifier = Modifier.clickable(enabled = !merging) {
                                        merging = true
                                        mergeDone = 0
                                        mergeTotal = 1
                                        scope.launch {
                                            val ok = runCatching {
                                                TakimiV21Coordinator.mergeDuplicatePair(
                                                    keepMangaId = item.recommendedKeepId,
                                                    dropMangaId = item.recommendedDropId,
                                                )
                                            }.getOrDefault(false)
                                            val updated = TakimiV21Coordinator.getCachedDuplicates().orEmpty()
                                            items = updated
                                            syncCheckedDefaults(updated)
                                            merging = false
                                            context.toast(
                                                if (ok) "Слито → ${item.recommendedKeepSourceName}" else "Не удалось слить пару",
                                            )
                                        }
                                    },
                                ) {
                                    Text(
                                        text = "Слить → ${item.recommendedKeepSourceName}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }

                                Spacer(modifier = Modifier.width(2.dp))

                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                                    color = Color.Transparent,
                                    modifier = Modifier.clickable(enabled = !merging) {
                                        TakimiLibraryAudit.dismissDuplicatePair(
                                            item.pair.firstMangaId,
                                            item.pair.secondMangaId,
                                        )
                                        TakimiV21Coordinator.removeCachedDuplicatePair(
                                            item.pair.firstMangaId,
                                            item.pair.secondMangaId,
                                        )
                                        dismissedCount = TakimiLibraryAudit.getDismissedDuplicatesCount()
                                        val updated = items.filterNot { it.pairKey == item.pairKey }
                                        items = updated
                                        syncCheckedDefaults(updated)
                                    },
                                ) {
                                    Text(
                                        text = "✕ Не дубль",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    )
                                }
                            }

                            HorizontalDivider(modifier = Modifier.padding(top = 4.dp))
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (!loading && !merging && selectedItems.isNotEmpty()) {
                TextButton(onClick = { confirmBatchMerge = true }) {
                    Text("Авто-слить (${selectedItems.size})")
                }
            }
        },
        dismissButton = {
            TextButton(
                enabled = !merging,
                onClick = onDismiss,
            ) { Text("Закрыть") }
        },
    )
}

@Composable
fun TakimiMangaV21Chips(
    mangaId: Long,
    modifier: Modifier = Modifier,
) {
    if (mangaId <= 0L) return
    val context = LocalContext.current
    val navigator = LocalNavigator.current

    val bridgeMap by TakimiChapterBridgeStore.linksByPrimary.collectAsState()
    val allBookmarks by TakimiPageBookmarkStore.bookmarks.collectAsState()
    val scanlatorMap by TakimiScanlatorPinStore.pinsByManga.collectAsState()
    val marathonQueue by TakimiMarathonStore.queue.collectAsState()

    val bridge = bridgeMap[mangaId]
    val mangaBookmarks = remember(allBookmarks, mangaId) {
        allBookmarks
            .filter { it.mangaId == mangaId }
            .sortedWith(compareByDescending<PageBookmarkEntry> { it.chapterNumber }.thenBy { it.pageIndex })
    }
    val scanlatorPin = scanlatorMap[mangaId]
    val marathonPos = marathonQueue.indexOf(mangaId)
    val marathonScope = rememberCoroutineScope()

    var showBridgeDialog by remember { mutableStateOf(false) }
    var showBookmarksDialog by remember { mutableStateOf(false) }
    var showScanlatorDialog by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FilterChip(
            selected = marathonPos >= 0,
            onClick = {
                // KMK -->
                marathonScope.launch { context.updateMarathon(mangaId, marathonPos < 0) }
                // KMK <--
            },
            label = {
                Text(if (marathonPos >= 0) "▶ Марафон #${marathonPos + 1}" else "+ Марафон")
            },
        )
        if (bridge != null) {
            val bridgeLabel = when {
                bridge.readChapterNumbers.isNotEmpty() ->
                    "Мост: ${bridge.bridgeSourceName} (проч. ${bridge.readChapterNumbers.size} гл.)"
                bridge.maxReadBridgedChapter >= 0.0 ->
                    "Мост: ${bridge.bridgeSourceName} (проч. до гл. ${bridge.maxReadBridgedChapter.toInt()})"
                else -> "Мост: ${bridge.bridgeSourceName}"
            }
            FilterChip(
                selected = true,
                onClick = { showBridgeDialog = true },
                label = { Text(bridgeLabel) },
            )
        }
        if (mangaBookmarks.isNotEmpty()) {
            FilterChip(
                selected = false,
                onClick = { showBookmarksDialog = true },
                label = { Text("Закладки стр. (${mangaBookmarks.size})") },
            )
        }
        if (scanlatorPin != null) {
            FilterChip(
                selected = scanlatorPin.isManualPin,
                onClick = { showScanlatorDialog = true },
                label = { Text("Перевод: ${scanlatorPin.scanlator}") },
            )
        }
    }

    if (showBridgeDialog && bridge != null) {
        val readInfo = when {
            bridge.readChapterNumbers.isNotEmpty() ->
                "Прочитано через мост глав: ${bridge.readChapterNumbers.size} (макс. гл. ${bridge.maxReadBridgedChapter.toInt()})."
            bridge.maxReadBridgedChapter >= 0.0 ->
                "Прочитано через мост до гл. ${bridge.maxReadBridgedChapter.toInt()}."
            else ->
                "Позиция моста: от гл. ${bridge.maxBridgedChapter.toInt().coerceAtLeast(0)} (отметка прочитанного идёт только после чтения)."
        }
        AlertDialog(
            onDismissRequest = { showBridgeDialog = false },
            title = { Text("Мост глав активен") },
            text = {
                Text(
                    "Источник-донор: ${bridge.bridgeSourceName}\n" +
                        "$readInfo\n" +
                        "Когда основной источник догонит прочитанные через мост главы, они отметятся автоматически.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showBridgeDialog = false
                        TakimiV21Coordinator.actionScope.launch {
                            context.toast("Мост: загружаю главу...")
                            val opened = TakimiV21Coordinator.openNextChapterViaBridgeLink(context, bridge)
                            if (!opened) {
                                context.toast("На ${bridge.bridgeSourceName} нет следующей главы — открываю карточку донора")
                                navigator?.push(MangaScreen(bridge.bridgeMangaId))
                            }
                        }
                    },
                ) { Text("Читать след.") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        onClick = {
                            showBridgeDialog = false
                            navigator?.push(MangaScreen(bridge.bridgeMangaId))
                        },
                    ) { Text("Донор") }
                    TextButton(
                        onClick = {
                            showBridgeDialog = false
                            TakimiV21Coordinator.actionScope.launch {
                                val closed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                    TakimiChapterBridgeStore.removeBridgeChecked(bridge)
                                }
                                context.toast(if (closed) "Мост закрыт" else "Мост изменился, занят миграцией или недоступен")
                            }
                        },
                    ) { Text("Закрыть") }
                }
            },
        )
    }

    if (showBookmarksDialog) {
        AlertDialog(
            onDismissRequest = { showBookmarksDialog = false },
            title = { Text("Закладки на страницы") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    mangaBookmarks.forEach { bm ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    showBookmarksDialog = false
                                    val intent = Intent(context, ReaderActivity::class.java).apply {
                                        putExtra("manga", mangaId)
                                        putExtra("chapter", bm.chapterId)
                                        putExtra("page", bm.pageIndex)
                                    }
                                    context.startActivity(intent)
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "${bm.chapterName.ifBlank { "Глава ${bm.chapterNumber}" }} • стр. ${bm.pageIndex + 1}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                if (bm.label.isNotBlank()) {
                                    Text(
                                        text = bm.label,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            IconButton(onClick = { TakimiPageBookmarkStore.remove(bm.id) }) {
                                Icon(Icons.Outlined.Delete, contentDescription = "Удалить")
                            }
                        }
                        HorizontalDivider()
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBookmarksDialog = false }) { Text("Закрыть") }
            },
        )
    }

    if (showScanlatorDialog) {
        var teams by remember { mutableStateOf<List<String>>(emptyList()) }
        LaunchedEffect(Unit) {
            val chs = runCatching { Injekt.get<GetChaptersByMangaId>().await(mangaId, applyFilter = false) }
                .getOrDefault(emptyList())
            teams = chs.mapNotNull { it.scanlator?.trim()?.takeIf(String::isNotEmpty) }.distinct().sorted()
        }
        AlertDialog(
            onDismissRequest = { showScanlatorDialog = false },
            title = { Text("Закреп переводчика") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    teams.forEach { team ->
                        val isSelected = scanlatorPin?.scanlator.equals(team, ignoreCase = true)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    TakimiScanlatorPinStore.setManualPin(mangaId, team)
                                    showScanlatorDialog = false
                                    context.toast("Закреплён переводчик: $team")
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(team, style = MaterialTheme.typography.bodyMedium)
                            if (isSelected) {
                                Text("✓", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        TakimiScanlatorPinStore.clearPin(mangaId)
                        showScanlatorDialog = false
                        context.toast("Закреп переводчика сброшен")
                    },
                ) { Text("Сбросить") }
            },
            dismissButton = {
                TextButton(onClick = { showScanlatorDialog = false }) { Text("Закрыть") }
            },
        )
    }
}

@Composable
fun TakimiMissingChaptersDialog(
    manga: Manga,
    missing: ChapterList.MissingCount,
    radarMatch: RadarMatch? = null,
    onTriggerRadar: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val navigator = LocalNavigator.current
    val scope = rememberCoroutineScope()
    val bridgeMap by TakimiChapterBridgeStore.linksByPrimary.collectAsState()
    val bridge = bridgeMap[manga.id]

    fun fmtCh(num: Double): String {
        if (num < 0.0) return "?"
        return if (num % 1.0 == 0.0) num.toInt().toString() else "%.1f".format(num)
    }

    val rangeText = if (missing.lowerChapterNumber >= 0.0 && missing.higherChapterNumber > 0.0) {
        "Пропущено глав: ${missing.count} (между гл. ${fmtCh(missing.lowerChapterNumber)} и гл. ${fmtCh(missing.higherChapterNumber)})"
    } else {
        "Пропущено глав: ${missing.count}"
    }
    val afterNum = if (missing.lowerChapterNumber >= 0.0) missing.lowerChapterNumber else 0.0

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Пропущенные главы") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(rangeText, style = MaterialTheme.typography.bodyMedium)
                if (bridge != null) {
                    Text(
                        text = "Активный Мост: ${bridge.bridgeSourceName}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else if (radarMatch != null) {
                    Text(
                        text = "Найден в Радаре: ${radarMatch.sourceName} (до гл. ${fmtCh(radarMatch.remoteMaxChapter)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                } else {
                    Text(
                        text = "Можно запустить Радар источников, чтобы найти недостающие главы на другом сайте и прочитать их через Мост.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            when {
                bridge != null -> {
                    TextButton(
                        onClick = {
                            onDismiss()
                            TakimiV21Coordinator.actionScope.launch {
                                context.toast("Мост: ищу гл. > ${fmtCh(afterNum)} на ${bridge.bridgeSourceName}...")
                                val opened = TakimiV21Coordinator.openNextChapterViaBridgeLink(
                                    context = context,
                                    link = bridge,
                                    afterChapterNumber = afterNum,
                                    beforeChapterNumber = missing.higherChapterNumber,
                                )
                                if (!opened) {
                                    context.toast("В этом диапазоне на доноре нет доступной главы")
                                }
                            }
                        },
                    ) { Text("Читать через Мост") }
                }
                radarMatch != null && radarMatch.remoteUrl.isNotBlank() -> {
                    TextButton(
                        onClick = {
                            onDismiss()
                            TakimiV21Coordinator.actionScope.launch {
                                context.toast("Мост: ищу гл. > ${fmtCh(afterNum)} на ${radarMatch.sourceName}...")
                                val opened = TakimiV21Coordinator.openBridgeNextChapter(
                                    context = context,
                                    primaryMangaId = manga.id,
                                    bridgeSourceId = radarMatch.sourceId,
                                    bridgeUrl = radarMatch.remoteUrl,
                                    bridgeTitle = radarMatch.remoteTitle.ifBlank { manga.title },
                                    bridgeThumbnailUrl = radarMatch.remoteThumbnailUrl,
                                    bridgeSourceName = radarMatch.sourceName,
                                    afterChapterNumber = afterNum,
                                    beforeChapterNumber = missing.higherChapterNumber,
                                )
                                if (!opened) {
                                    context.toast("Не удалось открыть главу на ${radarMatch.sourceName}")
                                }
                            }
                        },
                    ) { Text("Открыть на ${radarMatch.sourceName}") }
                }
                onTriggerRadar != null -> {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onTriggerRadar()
                            context.toast("Радар запущен — проверьте карточку сверху")
                        },
                    ) { Text("Найти в Радаре") }
                }
                else -> {
                    TextButton(onClick = onDismiss) { Text("OK") }
                }
            }
        },
        dismissButton = {
            Row {
                if ((bridge != null || radarMatch != null) && onTriggerRadar != null) {
                    TextButton(
                        onClick = {
                            onDismiss()
                            onTriggerRadar()
                            context.toast("Обновляю Радар...")
                        },
                    ) { Text("Радар") }
                }
                TextButton(onClick = onDismiss) { Text("Закрыть") }
            }
        },
    )
}
