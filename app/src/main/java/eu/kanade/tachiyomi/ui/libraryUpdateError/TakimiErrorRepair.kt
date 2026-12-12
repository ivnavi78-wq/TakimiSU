package eu.kanade.tachiyomi.ui.libraryUpdateError

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.ui.manga.RadarErrorCategory
import eu.kanade.tachiyomi.ui.manga.RadarErrorPolicy
import eu.kanade.tachiyomi.ui.manga.RadarRepairCandidate
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.MigrateMangaUseCase
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

private data class RepairScanRow(
    // KMK -->
    val reviewedError: LibraryUpdateError,
    // KMK <--
    val manga: Manga,
    val oldSourceName: String,
    val category: RadarErrorCategory,
    val maxReadChapter: Double,
    val candidate: RadarRepairCandidate?,
    val hasProgressWarning: Boolean,
    val checked: Boolean,
)

private enum class RepairPhase {
    CONFIG,
    SCANNING,
    REVIEW,
    APPLYING,
}

@Composable
fun TakimiErrorRepairDialog(
    items: List<LibraryUpdateErrorItem>,
    messages: List<LibraryUpdateErrorMessage>,
    fromManualSelection: Boolean,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val msgById = remember(messages) { messages.associate { it.id to it.message } }

    val classified = remember(items, msgById) {
        items.distinctBy { it.error.mangaId }.map { item ->
            val msg = msgById[item.error.messageId].orEmpty()
            Triple(item, msg, SourceRadar.classifyErrorMessage(msg))
        }
    }

    val urlBrokenCount = remember(classified) { classified.count { it.third == RadarErrorCategory.URL_OR_404 } }
    val deadSourceCount = remember(classified) { classified.count { it.third == RadarErrorCategory.DEAD_OR_MISSING_SOURCE } }
    val tempCount = remember(classified) { classified.count { it.third == RadarErrorCategory.TEMPORARY_OR_AUTH } }
    val restrictedCount = remember(classified) { classified.count { RadarErrorPolicy.classify(it.second) == RadarErrorPolicy.Kind.ACCESS_RESTRICTED } }
    val emptyCount = remember(classified) { classified.count { RadarErrorPolicy.classify(it.second) == RadarErrorPolicy.Kind.EMPTY_CHAPTERS } }

    var includeTemporary by remember { mutableStateOf(false) }
    var phase by remember { mutableStateOf(RepairPhase.CONFIG) }
    var scanJob by remember { mutableStateOf<Job?>(null) }

    var progressDone by remember { mutableIntStateOf(0) }
    var progressTotal by remember { mutableIntStateOf(0) }
    var currentTitle by remember { mutableStateOf("") }
    val results = remember { mutableStateListOf<RepairScanRow>() }

    DisposableEffect(Unit) {
        onDispose { scanJob?.cancel() }
    }

    fun fmtCh(v: Double): String {
        if (v <= 0.0) return "0"
        return if (v % 1.0 == 0.0) v.toInt().toString() else "%.1f".format(v)
    }

    val targetsToScan = remember(classified, includeTemporary) {
        classified.filter { (_, _, cat) ->
            cat != RadarErrorCategory.TEMPORARY_OR_AUTH || includeTemporary
        }
    }

    fun startScanning() {
        if (targetsToScan.isEmpty()) {
            context.toast("Нет тайтлов для проверки")
            return
        }
        results.clear()
        progressDone = 0
        progressTotal = targetsToScan.size
        phase = RepairPhase.SCANNING

        scanJob?.cancel()
        scanJob = scope.launch {
            val prefStore = Injekt.get<PreferenceStore>()
            val sourcePrefs = Injekt.get<SourcePreferences>()
            val sourceManager = Injekt.get<SourceManager>()
            val getManga = Injekt.get<GetManga>()
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val radar = SourceRadar(prefStore, sourcePrefs, sourceManager)

            for ((errItem, _, cat) in targetsToScan) {
                if (!isActive) break
                val manga = withIOContext { getManga.awaitStrict(errItem.error.mangaId) }
                if (manga == null || !manga.favorite) {
                    progressDone++
                    continue
                }
                currentTitle = manga.title
                val localChapters = withIOContext {
                    runCatching { getChapters.awaitStrict(manga.id, applyFilter = false) }
                        .onFailure { if (it is CancellationException) throw it }.getOrNull()
                }
                if (localChapters == null) {
                    progressDone++
                    continue
                }
                val bridgedMax = TakimiChapterBridgeStore.getLinkForPrimary(manga.id)?.maxReadBridgedChapter?.takeIf { it >= 0.0 } ?: 0.0
                val maxRead = maxOf(
                    localChapters.filter { it.read }.maxOfOrNull { it.chapterNumber } ?: 0.0,
                    bridgedMax,
                )

                val candidate = withIOContext {
                    if (!includeTemporary && SourceRateLimiter.remainingCooldownMillis(manga.source) > 0L) return@withIOContext null
                    radar.findRepairCandidate(
                        manga = manga,
                        localChapters = localChapters,
                        trySameSourceFirst = (cat == RadarErrorCategory.URL_OR_404),
                        automatic = false,
                    )
                }
                val progressWarn = candidate != null && maxRead > 0.0 && candidate.remoteMaxChapter + 0.001 < maxRead
                results += RepairScanRow(
                    // KMK -->
                    reviewedError = errItem.error.snapshot(),
                    // KMK <--
                    manga = manga,
                    oldSourceName = errItem.sourceName,
                    category = cat,
                    maxReadChapter = maxRead,
                    candidate = candidate,
                    hasProgressWarning = progressWarn,
                    checked = candidate != null && !progressWarn && cat != RadarErrorCategory.TEMPORARY_OR_AUTH,
                )
                progressDone++
            }
            phase = RepairPhase.REVIEW
        }
    }

    fun applySelected() {
        val selectedRows = results.filter { it.checked && it.candidate != null }
        if (selectedRows.isEmpty()) {
            context.toast("Ничего не выбрано")
            return
        }
        phase = RepairPhase.APPLYING
        progressDone = 0
        progressTotal = selectedRows.size

        scanJob?.cancel()
        scanJob = scope.launch {
            val networkToLocal = Injekt.get<NetworkToLocalManga>()
            val migrateUseCase = Injekt.get<MigrateMangaUseCase>()
            val getManga = Injekt.get<GetManga>()
            val deleteErrors = Injekt.get<DeleteLibraryUpdateErrors>()
            val radar = SourceRadar(Injekt.get<PreferenceStore>(), Injekt.get<SourcePreferences>(), Injekt.get<SourceManager>())

            var okCount = 0
            var failCount = 0
            // KMK -->
            val liveErrors = Injekt.get<GetLibraryUpdateErrors>()
            val fixedErrors = mutableListOf<LibraryUpdateError>()
            // KMK <--

            for (row in selectedRows) {
                if (!isActive) break
                val cand = row.candidate ?: continue
                currentTitle = row.manga.title
                val migrated = withIOContext {
                    runCatching {
                        val current = getManga.awaitStrict(row.manga.id) ?: return@runCatching false
                        if (!current.favorite || current.source != row.manga.source || current.url != row.manga.url ||
                            getManga.awaitAllExact(current.url, current.source).singleOrNull()?.id != current.id
                        ) {
                            return@runCatching false
                        }
                        if (getManga.awaitAllExact(cand.remoteUrl, cand.sourceId).size > 1) return@runCatching false
                        if (SourceRateLimiter.remainingCooldownMillis(cand.sourceId) > 0L) return@runCatching false
                        if (!radar.verifyReplacementIdentity(current, cand.sourceId, cand.remoteUrl, cand.remoteTitle)) return@runCatching false
                        val target = networkToLocal.invoke(
                            manga = Manga.create().copy(
                                source = cand.sourceId,
                                url = cand.remoteUrl,
                                ogTitle = cand.remoteTitle.ifBlank { row.manga.title },
                                ogThumbnailUrl = cand.remoteThumbnailUrl,
                            ),
                            updateInfo = false,
                        )
                        if (target.id == current.id || target.source != cand.sourceId || target.url != cand.remoteUrl ||
                            getManga.awaitAllExact(cand.remoteUrl, cand.sourceId).singleOrNull()?.id != target.id
                        ) {
                            return@runCatching false
                        }
                        // KMK --> A retry may have succeeded or replaced this error with a login prompt.
                        if (!liveErrors.isCurrent(row.reviewedError)) return@runCatching false
                        // KMK <--
                        migrateUseCase.migrateVerifiedRadar(
                            current = current,
                            target = target,
                            presetFlags = MigrationFlag.entries.filterNot { it == MigrationFlag.REMOVE_DOWNLOAD }.toSet(),
                        )
                        val verified = getManga.awaitStrict(target.id)
                        val oldAfter = getManga.awaitStrict(row.manga.id)
                        verified?.favorite == true && verified.source == cand.sourceId && verified.url == cand.remoteUrl &&
                            oldAfter?.favorite == false && oldAfter.source == current.source && oldAfter.url == current.url
                    }.onFailure { if (it is CancellationException) throw it }.getOrDefault(false)
                }
                if (migrated) {
                    okCount++
                    // KMK -->
                    fixedErrors += row.reviewedError
                    // KMK <--
                } else {
                    failCount++
                }
                progressDone++
            }

            // KMK -->
            if (fixedErrors.isNotEmpty()) {
                withIOContext {
                    deleteErrors.deleteUnchanged(fixedErrors).forEach { SourceRadar.clearBrokenError(it) }
                }
            }
            // KMK <--

            val msg = if (failCount > 0) {
                "Починено: $okCount, ошибок: $failCount (неудачные оставлены на месте)"
            } else {
                "Починено тайтлов: $okCount"
            }
            context.toast(msg)
            onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = {
            if (phase != RepairPhase.APPLYING) {
                scanJob?.cancel()
                onDismiss()
            }
        },
        title = {
            Text(
                when (phase) {
                    RepairPhase.CONFIG -> "Умная починка ошибок (Радар)"
                    RepairPhase.SCANNING -> "Поиск живых копий..."
                    RepairPhase.REVIEW -> "Предпросмотр починки"
                    RepairPhase.APPLYING -> "Перенос тайтлов..."
                },
            )
        },
        text = {
            when (phase) {
                RepairPhase.CONFIG -> {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Безопасный режим: сначала только поиск, перенос — только после твоего подтверждения. Недоступные везде тайтлы остаются в библиотеке.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Text("• 404 / битый URL (сначала чиним URL на том же сайте): $urlBrokenCount", style = MaterialTheme.typography.bodyMedium)
                        Text("• Отсутствующий источник: $deadSourceCount", style = MaterialTheme.typography.bodyMedium)
                        Text("• Ограничения доступа: $restrictedCount; пустые главы: $emptyCount", style = MaterialTheme.typography.bodyMedium)
                        Text("• Временные или неоднозначные ошибки (включая ограничения и пустые главы): $tempCount", style = MaterialTheme.typography.bodyMedium)
                        if (tempCount > 0) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    // KMK -->
                                    .heightIn(min = 48.dp)
                                    .toggleable(value = includeTemporary, role = Role.Switch) { includeTemporary = it }
                                    // KMK <--
                                    .padding(top = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Дополнительно искать варианты для неоднозначных ошибок",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                                )
                                // KMK -->
                                Switch(checked = includeTemporary, onCheckedChange = null)
                                // KMK <--
                            }
                        }
                        Text(
                            text = "К проверке: ${targetsToScan.size}",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                RepairPhase.SCANNING, RepairPhase.APPLYING -> {
                    val frac = if (progressTotal > 0) progressDone.toFloat() / progressTotal.toFloat() else 0f
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        LinearProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "$progressDone / $progressTotal — $currentTitle",
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (phase == RepairPhase.SCANNING) {
                            val foundSoFar = results.count { it.candidate != null }
                            Text(
                                text = "Найдено решений: $foundSoFar",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }

                RepairPhase.REVIEW -> {
                    val foundCount = results.count { it.candidate != null }
                    val unmatchedCount = results.size - foundCount
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Найдено: $foundCount • Останутся как есть: $unmatchedCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        HorizontalDivider()
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(results.indices.toList()) { idx ->
                                val row = results[idx]
                                val cand = row.candidate
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        // KMK -->
                                        .heightIn(min = 48.dp)
                                        .toggleable(value = row.checked, enabled = cand != null, role = Role.Checkbox) {
                                            results[idx] = row.copy(checked = it)
                                        }
                                        // KMK <--
                                        .padding(vertical = 2.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Checkbox(
                                        checked = row.checked,
                                        enabled = cand != null,
                                        // KMK -->
                                        onCheckedChange = null,
                                        modifier = Modifier.padding(end = 12.dp),
                                        // KMK <--
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = row.manga.title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (cand != null) {
                                            val actionLabel = if (cand.isSameSourceUrlFix) {
                                                "Починить URL (${cand.sourceName}, гл. ${fmtCh(cand.remoteMaxChapter)})"
                                            } else {
                                                "${row.oldSourceName} → ${cand.sourceName} (гл. ${fmtCh(cand.remoteMaxChapter)})"
                                            }
                                            Text(
                                                text = actionLabel,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.primary,
                                            )
                                            if (row.hasProgressWarning) {
                                                Text(
                                                    text = "⚠ Прочитано до гл. ${fmtCh(row.maxReadChapter)} — на новом сайте меньше глав",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                        } else {
                                            Text(
                                                text = "Замен не найдено — останется в библиотеке",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            when (phase) {
                RepairPhase.CONFIG -> {
                    TextButton(
                        enabled = targetsToScan.isNotEmpty(),
                        onClick = { startScanning() },
                    ) { Text("Найти решения") }
                }
                RepairPhase.SCANNING -> {
                    TextButton(
                        onClick = {
                            scanJob?.cancel()
                            phase = RepairPhase.REVIEW
                        },
                    ) { Text("Остановить и показать") }
                }
                RepairPhase.REVIEW -> {
                    val selectedCount = results.count { it.checked && it.candidate != null }
                    TextButton(
                        enabled = selectedCount > 0,
                        onClick = { applySelected() },
                    ) { Text("Применить ($selectedCount)") }
                }
                RepairPhase.APPLYING -> {}
            }
        },
        dismissButton = {
            if (phase != RepairPhase.APPLYING) {
                TextButton(
                    onClick = {
                        scanJob?.cancel()
                        onDismiss()
                    },
                ) { Text("Закрыть") }
            }
        },
    )
}
