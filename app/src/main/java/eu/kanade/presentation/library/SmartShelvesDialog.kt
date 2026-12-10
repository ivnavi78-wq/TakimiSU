package eu.kanade.presentation.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.library.SMART_SHELF_ID_START
import eu.kanade.tachiyomi.ui.library.SmartShelfRule
import eu.kanade.tachiyomi.ui.library.SmartShelfSort
import eu.kanade.tachiyomi.ui.library.SmartShelfStatus
import eu.kanade.tachiyomi.ui.library.SmartShelfStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

// KMK -->
@Serializable
private data class SmartShelvesDraft(
    val enabled: Boolean,
    val shelves: List<SmartShelfRule>,
    val editingRule: SmartShelfRule? = null,
)

private val SmartShelvesDraftSaver = Saver<SmartShelvesDraft, String>(
    save = { Json.encodeToString(it) },
    restore = { saved -> runCatching { Json.decodeFromString<SmartShelvesDraft>(saved) }.getOrNull() },
)
// KMK <--

// KMK -->
@Composable
fun SmartShelvesDialog(
    initialEnabled: Boolean,
    initialShelves: List<SmartShelfRule>,
    onDismissRequest: () -> Unit,
    onSave: (enabled: Boolean, shelves: List<SmartShelfRule>) -> Unit,
) {
    // KMK -->
    var draft by rememberSaveable(stateSaver = SmartShelvesDraftSaver) {
        mutableStateOf(SmartShelvesDraft(enabled = initialEnabled, shelves = initialShelves))
    }

    val currentEdit = draft.editingRule
    if (currentEdit != null) {
        SmartShelfEditorDialog(
            initialRule = currentEdit,
            onDismiss = { draft = draft.copy(editingRule = null) },
            onConfirm = { updated ->
                val shelves = draft.shelves
                val exists = shelves.any { it.id == updated.id }
                draft = draft.copy(
                    shelves = if (exists) {
                        shelves.map { if (it.id == updated.id) updated else it }
                    } else {
                        shelves + updated
                    },
                    editingRule = null,
                )
            },
        )
        return
    }
    // KMK <--

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = { Text("Живые полки") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    // KMK -->
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(value = draft.enabled, role = Role.Switch, onValueChange = { draft = draft.copy(enabled = it) }),
                    // KMK <--
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Показывать умные вкладки",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                    )
                    Switch(
                        checked = draft.enabled,
                        // KMK -->
                        onCheckedChange = null,
                        // KMK <--
                    )
                }

                HorizontalDivider()

                draft.shelves.forEachIndexed { index, rule ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = Color.Transparent),
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                // KMK -->
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .toggleable(
                                        value = rule.enabled,
                                        role = Role.Switch,
                                        onValueChange = { checked ->
                                            draft = draft.copy(
                                                shelves = draft.shelves.map {
                                                    if (it.id == rule.id) it.copy(enabled = checked) else it
                                                },
                                            )
                                        },
                                    ),
                                // KMK <--
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = rule.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = summarizeRule(rule),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Switch(
                                    checked = rule.enabled,
                                    // KMK -->
                                    onCheckedChange = null,
                                    // KMK <--
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                IconButton(
                                    enabled = index > 0,
                                    onClick = {
                                        val mutable = draft.shelves.toMutableList()
                                        val item = mutable.removeAt(index)
                                        mutable.add(index - 1, item)
                                        draft = draft.copy(shelves = mutable)
                                    },
                                ) {
                                    Icon(Icons.Outlined.ArrowUpward, contentDescription = "Вверх")
                                }
                                IconButton(
                                    enabled = index < draft.shelves.lastIndex,
                                    onClick = {
                                        val mutable = draft.shelves.toMutableList()
                                        val item = mutable.removeAt(index)
                                        mutable.add(index + 1, item)
                                        draft = draft.copy(shelves = mutable)
                                    },
                                ) {
                                    Icon(Icons.Outlined.ArrowDownward, contentDescription = "Вниз")
                                }
                                IconButton(onClick = { draft = draft.copy(editingRule = rule) }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = "Изменить")
                                }
                                IconButton(
                                    onClick = {
                                        draft = draft.copy(shelves = draft.shelves.filterNot { it.id == rule.id })
                                    },
                                ) {
                                    Icon(
                                        Icons.Outlined.Delete,
                                        contentDescription = "Удалить",
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }

                // KMK -->
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // KMK <--
                    FilledTonalButton(
                        onClick = {
                            val nextId = (draft.shelves.minOfOrNull { it.id } ?: SMART_SHELF_ID_START)
                                .coerceAtMost(SMART_SHELF_ID_START) - 1L
                            draft = draft.copy(
                                editingRule = SmartShelfRule(
                                    id = nextId,
                                    name = "Новая полка",
                                    enabled = true,
                                    minUnread = 1,
                                ),
                            )
                        },
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null)
                        Text(" Новая")
                    }
                    OutlinedButton(
                        onClick = { draft = draft.copy(shelves = SmartShelfStore.defaultShelves()) },
                    ) {
                        Icon(Icons.Outlined.Refresh, contentDescription = null)
                        Text(" Сброс")
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text("Отмена")
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(draft.enabled, draft.shelves) }) {
                Text("Сохранить")
            }
        },
    )
}
// KMK <--

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SmartShelfEditorDialog(
    initialRule: SmartShelfRule,
    onDismiss: () -> Unit,
    onConfirm: (SmartShelfRule) -> Unit,
) {
    // KMK -->
    var name by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.name) }
    var minUnread by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.minUnread?.toString().orEmpty()) }
    var maxUnread by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.maxUnread?.toString().orEmpty()) }
    var minDays by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.minDaysSinceLastRead?.toString().orEmpty()) }
    var maxDays by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.maxDaysSinceLastRead?.toString().orEmpty()) }
    var minTotal by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.minTotalChapters?.toString().orEmpty()) }
    var maxTotal by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.maxTotalChapters?.toString().orEmpty()) }
    var statusFilter by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.statusFilter) }
    var onlyStarted by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.onlyStarted) }
    var onlyDownloaded by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.onlyDownloaded) }
    var onlyBookmarked by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.onlyBookmarked) }
    var onlyRadarAhead by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.onlyRadarAhead) }
    var maxDaysUpdated by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.maxDaysSinceUpdated?.toString().orEmpty()) }
    var sourceLanguages by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.sourceLanguages) }
    var hideWhenEmpty by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.hideWhenEmpty) }
    var includeGenres by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.includeGenres) }
    var excludeGenres by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.excludeGenres) }
    var minRating by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.minRating?.toString().orEmpty()) }
    var sortMode by rememberSaveable(initialRule.id) { mutableStateOf(initialRule.sortMode) }
    // KMK <--

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Правило полки") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // KMK -->
                SmartShelfTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = "Название полки",
                    modifier = Modifier.fillMaxWidth(),
                )
                // KMK <--

                NumberPairRow(
                    leftLabel = "Непрочит. от",
                    leftValue = minUnread,
                    onLeftChange = { minUnread = it.filter(Char::isDigit) },
                    rightLabel = "до",
                    rightValue = maxUnread,
                    onRightChange = { maxUnread = it.filter(Char::isDigit) },
                )

                NumberPairRow(
                    leftLabel = "Пауза дней от",
                    leftValue = minDays,
                    onLeftChange = { minDays = it.filter(Char::isDigit) },
                    rightLabel = "до",
                    rightValue = maxDays,
                    onRightChange = { maxDays = it.filter(Char::isDigit) },
                )

                NumberPairRow(
                    leftLabel = "Всего глав от",
                    leftValue = minTotal,
                    onLeftChange = { minTotal = it.filter(Char::isDigit) },
                    rightLabel = "до",
                    rightValue = maxTotal,
                    onRightChange = { maxTotal = it.filter(Char::isDigit) },
                )

                Text("Статус тайтла", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    // KMK -->
                    modifier = Modifier.selectableGroup(),
                    // KMK <--
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SmartShelfStatus.entries.forEach { status ->
                        FilterChip(
                            // KMK -->
                            modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                            // KMK <--
                            selected = statusFilter == status,
                            onClick = { statusFilter = status },
                            label = { Text(status.label) },
                        )
                    }
                }

                Text("Условия", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FilterChip(
                        // KMK -->
                        modifier = Modifier.heightIn(min = 48.dp),
                        // KMK <--
                        selected = onlyStarted,
                        onClick = { onlyStarted = !onlyStarted },
                        label = { Text("Только начатые") },
                    )
                    FilterChip(
                        // KMK -->
                        modifier = Modifier.heightIn(min = 48.dp),
                        // KMK <--
                        selected = onlyDownloaded,
                        onClick = { onlyDownloaded = !onlyDownloaded },
                        label = { Text("Скачанные") },
                    )
                    FilterChip(
                        // KMK -->
                        modifier = Modifier.heightIn(min = 48.dp),
                        // KMK <--
                        selected = onlyBookmarked,
                        onClick = { onlyBookmarked = !onlyBookmarked },
                        label = { Text("С закладками") },
                    )
                    FilterChip(
                        // KMK -->
                        modifier = Modifier.heightIn(min = 48.dp),
                        // KMK <--
                        selected = onlyRadarAhead,
                        onClick = { onlyRadarAhead = !onlyRadarAhead },
                        label = { Text("⚡ Опережение Радара") },
                    )
                    FilterChip(
                        // KMK -->
                        modifier = Modifier.heightIn(min = 48.dp),
                        // KMK <--
                        selected = hideWhenEmpty,
                        onClick = { hideWhenEmpty = !hideWhenEmpty },
                        label = { Text("Скрывать пустую") },
                    )
                }

                // KMK -->
                SmartShelfTextField(
                    value = includeGenres,
                    onValueChange = { includeGenres = it },
                    label = "Включить теги (через запятую)",
                    modifier = Modifier.fillMaxWidth(),
                )

                SmartShelfTextField(
                    value = excludeGenres,
                    onValueChange = { excludeGenres = it },
                    label = "Исключить теги (через запятую)",
                    modifier = Modifier.fillMaxWidth(),
                )
                SmartShelfTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = maxDaysUpdated,
                    onValueChange = { maxDaysUpdated = it.filter(Char::isDigit) },
                    label = "Обновлялось не позже (дней)",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                SmartShelfTextField(
                    modifier = Modifier.fillMaxWidth(),
                    value = sourceLanguages,
                    onValueChange = { sourceLanguages = it },
                    label = "Языки источника (через запятую, напр. ru, en)",
                )
                SmartShelfTextField(
                    value = minRating,
                    onValueChange = { value -> minRating = value.filter { it.isDigit() }.take(2) },
                    label = "Мин. оценка ★ (1–10)",
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                )
                // KMK <--

                Spacer(modifier = Modifier.height(2.dp))
                Text("Сортировка внутри полки", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    // KMK -->
                    modifier = Modifier.selectableGroup(),
                    // KMK <--
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    SmartShelfSort.entries.forEach { sort ->
                        FilterChip(
                            // KMK -->
                            modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton },
                            // KMK <--
                            selected = sortMode == sort,
                            onClick = { sortMode = sort },
                            label = { Text(sort.label) },
                        )
                    }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Назад")
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val cleanName = name.trim().ifEmpty { "Полка" }
                    onConfirm(
                        initialRule.copy(
                            name = cleanName,
                            minUnread = minUnread.toIntOrNull(),
                            maxUnread = maxUnread.toIntOrNull(),
                            minDaysSinceLastRead = minDays.toIntOrNull(),
                            maxDaysSinceLastRead = maxDays.toIntOrNull(),
                            minTotalChapters = minTotal.toIntOrNull(),
                            maxTotalChapters = maxTotal.toIntOrNull(),
                            statusFilter = statusFilter,
                            onlyStarted = onlyStarted,
                            onlyDownloaded = onlyDownloaded,
                            onlyBookmarked = onlyBookmarked,
                            onlyRadarAhead = onlyRadarAhead,
                            maxDaysSinceUpdated = maxDaysUpdated.toIntOrNull(),
                            sourceLanguages = sourceLanguages.trim(),
                            hideWhenEmpty = hideWhenEmpty,
                            includeGenres = includeGenres.trim(),
                            excludeGenres = excludeGenres.trim(),
                            minRating = minRating.toIntOrNull()?.takeIf { it > 0 }?.coerceIn(1, 10),
                            sortMode = sortMode,
                        ),
                    )
                },
            ) {
                Text("Применить")
            }
        },
    )
}

// KMK -->
@Composable
private fun NumberPairRow(
    leftLabel: String,
    leftValue: String,
    onLeftChange: (String) -> Unit,
    rightLabel: String,
    rightValue: String,
    onRightChange: (String) -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val numberKeyboard = KeyboardOptions(keyboardType = KeyboardType.Number)
        if (maxWidth.value >= 260f * LocalDensity.current.fontScale) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmartShelfTextField(leftLabel, leftValue, onLeftChange, Modifier.weight(1f), numberKeyboard)
                SmartShelfTextField(rightLabel, rightValue, onRightChange, Modifier.weight(1f), numberKeyboard)
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SmartShelfTextField(leftLabel, leftValue, onLeftChange, Modifier.fillMaxWidth(), numberKeyboard)
                SmartShelfTextField(rightLabel, rightValue, onRightChange, Modifier.fillMaxWidth(), numberKeyboard)
            }
        }
    }
}

@Composable
private fun SmartShelfTextField(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            keyboardOptions = keyboardOptions,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
        )
    }
}
// KMK <--

private fun summarizeRule(rule: SmartShelfRule): String {
    val parts = mutableListOf<String>()
    if (rule.minUnread != null || rule.maxUnread != null) {
        parts += "непрочит. ${rule.minUnread ?: 0}..${rule.maxUnread?.toString() ?: "∞"}"
    }
    if (rule.minDaysSinceLastRead != null) {
        parts += "пауза ≥ ${rule.minDaysSinceLastRead} дн."
    }
    if (rule.maxDaysSinceLastRead != null) {
        parts += "читал ≤ ${rule.maxDaysSinceLastRead} дн."
    }
    if (rule.minTotalChapters != null || rule.maxTotalChapters != null) {
        parts += "глав ${rule.minTotalChapters ?: 0}..${rule.maxTotalChapters?.toString() ?: "∞"}"
    }
    if (rule.statusFilter != SmartShelfStatus.ANY) {
        parts += rule.statusFilter.label.lowercase()
    }
    if (rule.onlyStarted) parts += "начатые"
    if (rule.onlyDownloaded) parts += "скачанные"
    if (rule.minRating != null) parts.add("★${rule.minRating}+")
    if (rule.onlyBookmarked) parts += "закладки"
    if (rule.onlyRadarAhead) parts += "⚡ радар"
    if (rule.maxDaysSinceUpdated != null) parts += "обновл. ≤${rule.maxDaysSinceUpdated}д"
    if (rule.sourceLanguages.isNotBlank()) parts += "язык: ${rule.sourceLanguages}"
    if (rule.includeGenres.isNotBlank()) parts += "+теги: ${rule.includeGenres}"
    if (rule.excludeGenres.isNotBlank()) parts += "-теги: ${rule.excludeGenres}"
    return if (parts.isEmpty()) "Все тайтлы библиотеки" else parts.joinToString(" • ")
}
