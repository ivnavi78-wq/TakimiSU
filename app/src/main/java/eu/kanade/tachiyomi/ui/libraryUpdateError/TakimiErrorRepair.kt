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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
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
import mihon.domain.migration.usecases.ChapterProgressConflict
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.StaleChapterReview
import mihon.feature.migration.list.components.NumberedMoveDialog
import mihon.feature.migration.list.components.ReviewedTitle
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.domain.libraryUpdateError.interactor.DeleteLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.core.common.i18n.stringResource as contextStringResource

private data class RepairScanRow(
    // KMK -->
    val reviewedError: LibraryUpdateError,
    // KMK <--
    val manga: Manga,
    val oldSourceName: String,
    val maxReadChapter: Double,
    val candidate: RadarRepairCandidate?,
    val hasProgressWarning: Boolean,
    val checked: Boolean,
    // KMK -->
    val conflict: ChapterProgressConflict? = null,
    // KMK <--
)

private enum class RepairPhase {
    CONFIG,
    SCANNING,
    REVIEW,
    APPLYING,
}

// KMK -->
@Composable
private fun RepairOption(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}
// KMK <--

@Composable
fun TakimiErrorRepairDialog(
    items: List<LibraryUpdateErrorItem>,
    messages: List<LibraryUpdateErrorMessage>,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val msgById = remember(messages) { messages.associate { it.id to it.message } }

    // KMK --> The counts and the review share a single classification per distinct message.
    val classified = remember(items, msgById) {
        val kinds = mutableMapOf<Long, RadarErrorPolicy.Kind>()
        items.distinctBy { it.error.mangaId }.map { item ->
            val kind = kinds.getOrPut(item.error.messageId) {
                RadarErrorPolicy.classify(msgById[item.error.messageId].orEmpty())
            }
            Triple(item, kind, RadarErrorPolicy.repairCategory(kind))
        }
    }

    val urlBrokenCount = remember(classified) { classified.count { it.third == RadarErrorCategory.URL_OR_404 } }
    val deadSourceCount = remember(classified) { classified.count { it.third == RadarErrorCategory.DEAD_OR_MISSING_SOURCE } }
    val tempCount = remember(classified) { classified.count { it.third == RadarErrorCategory.TEMPORARY_OR_AUTH } }
    val restrictedCount = remember(classified) { classified.count { it.second == RadarErrorPolicy.Kind.ACCESS_RESTRICTED } }
    val emptyCount = remember(classified) { classified.count { it.second == RadarErrorPolicy.Kind.EMPTY_CHAPTERS } }
    val notFoundHintCount = remember(classified) { classified.count { it.second == RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT } }
    val loginCount = remember(classified) { classified.count { it.second == RadarErrorPolicy.Kind.AUTH_REQUIRED } }
    var repairScope by remember { mutableStateOf(RepairScope.DEFAULT) }
    val sameSourceOnly = repairScope == RepairScope.SAME_SOURCE_ONLY
    val targetsToScan = remember(classified, repairScope) {
        classified.filter { (_, _, category) -> repairScope.accepts(category) }
    }
    // KMK <--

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
            // KMK -->
            val errors = Injekt.get<GetLibraryUpdateErrors>()
            // KMK <--
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val radar = SourceRadar(prefStore, sourcePrefs, sourceManager)

            // KMK -->
            for ((errItem, kind, cat) in targetsToScan) {
                // KMK <--
                if (!isActive) break
                // KMK --> The error may have disappeared or changed during the previous scan.
                val manga = withIOContext {
                    try {
                        if (!errors.isCurrent(errItem.error.snapshot())) return@withIOContext null
                        getManga.awaitStrict(errItem.error.mangaId)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                }
                if (manga == null || !manga.favorite || manga.source != errItem.error.mangaSource) {
                    // KMK <--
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
                    // KMK --> The Radar checks cooldowns for each candidate source independently.
                    if (repairScope != RepairScope.INCLUDE_TEMPORARY && SourceRateLimiter.remainingCooldownMillis(manga.source) > 0L) {
                        return@withIOContext null
                    }
                    try {
                        radar.findRepairCandidate(
                            manga = manga,
                            localChapters = localChapters,
                            // KMK --> Optional manual review only. Keep this row unchecked.
                            trySameSourceFirst = cat == RadarErrorCategory.URL_OR_404 || kind == RadarErrorPolicy.Kind.NOT_FOUND_WITH_LOGIN_HINT,
                            // KMK <--
                            automatic = false,
                            sameSourceOnly = sameSourceOnly,
                        )
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                    // KMK <--
                }
                val progressWarn = candidate != null && maxRead > 0.0 && candidate.remoteMaxChapter + 0.001 < maxRead
                results += RepairScanRow(
                    // KMK -->
                    reviewedError = errItem.error.snapshot(),
                    // KMK <--
                    manga = manga,
                    oldSourceName = errItem.sourceName,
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

    // KMK -->
    val reviewingConflicts = results.firstOrNull()?.conflict != null
    var showNumbers by remember { mutableStateOf(false) }
    var applyingCopy by remember { mutableStateOf(false) }

    fun applySelected(approvals: Map<Long, ChapterMoveReview>? = null) {
        if (phase != RepairPhase.REVIEW) return
        val copyingConflicts = reviewingConflicts && approvals == null
        val selectedRows = results.filter { row ->
            row.checked && row.candidate != null && (approvals == null || approvals[row.manga.id]?.let { it == row.conflict?.numbered } == true)
        }
        applyingCopy = copyingConflicts
        // KMK <--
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
            val conflicts = mutableListOf<RepairScanRow>()
            var stale = false
            // KMK <--

            for (row in selectedRows) {
                if (!isActive) break
                val cand = row.candidate ?: continue
                currentTitle = row.manga.title
                // KMK -->
                val attempt = withIOContext {
                    runCatching {
                        // KMK -->
                        if (!liveErrors.isCurrent(row.reviewedError)) return@runCatching false
                        // KMK <--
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
                        val flags = MigrationFlag.entries.filterNot { it == MigrationFlag.REMOVE_DOWNLOAD }.toSet()
                        if (approvals != null) {
                            migrateUseCase.moveByNumber(current, target, flags, approvals.getValue(row.manga.id), radar = true)
                        } else {
                            migrateUseCase.migrateVerifiedRadar(current, target, flags, replace = !copyingConflicts)
                        }
                        val verified = getManga.awaitStrict(target.id)
                        val oldAfter = getManga.awaitStrict(row.manga.id)
                        verified?.favorite == true && verified.source == cand.sourceId && verified.url == cand.remoteUrl &&
                            oldAfter != null && oldAfter.favorite == copyingConflicts && oldAfter.source == current.source && oldAfter.url == current.url
                    }.onFailure { if (it is CancellationException) throw it }
                }
                if (attempt.exceptionOrNull() is StaleChapterReview) stale = true
                val conflict = attempt.exceptionOrNull() as? ChapterProgressConflict
                if (conflict != null && !copyingConflicts) {
                    conflicts += row.copy(checked = true, conflict = conflict)
                    failCount++
                } else if (attempt.getOrDefault(false)) {
                    okCount++
                    // KMK -->
                    if (!copyingConflicts) fixedErrors += row.reviewedError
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

            // KMK -->
            if (copyingConflicts) {
                context.toast(context.contextStringResource(KMR.strings.transfer_copy_summary, okCount, failCount))
                onDismiss()
                return@launch
            }
            // KMK <--
            val msg = if (failCount > 0) {
                "Починено: $okCount, ошибок: $failCount (неудачные оставлены на месте)"
            } else {
                "Починено тайтлов: $okCount"
            }
            context.toast(if (stale && selectedRows.size == 1) context.contextStringResource(KMR.strings.transfer_review_changed) else msg)
            // KMK -->
            if (conflicts.isEmpty()) {
                onDismiss()
            } else {
                results.clear()
                results.addAll(conflicts)
                progressTotal = conflicts.size
                phase = RepairPhase.REVIEW
            }
            // KMK <--
        }
    }

    // KMK -->
    if (showNumbers && phase == RepairPhase.REVIEW) {
        val rows = results.filter { it.checked && it.conflict != null }.map { row ->
            ReviewedTitle(
                row.manga.id,
                row.manga.title,
                "${row.oldSourceName} → ${row.candidate?.sourceName.orEmpty()}",
                row.conflict?.numbered,
            )
        }
        NumberedMoveDialog(
            rows,
            onDismiss = { showNumbers = false },
            onConfirm = {
                showNumbers = false
                applySelected(it)
            },
        )
        return
    }
    // KMK <--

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
                    // KMK -->
                    RepairPhase.REVIEW -> if (reviewingConflicts) stringResource(KMR.strings.transfer_review_heading) else "Предпросмотр починки"
                    RepairPhase.APPLYING -> if (applyingCopy) stringResource(KMR.strings.transfer_copy_title) else "Перенос тайтлов..."
                    // KMK <--
                },
            )
        },
        text = {
            when (phase) {
                RepairPhase.CONFIG -> {
                    // KMK -->
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(KMR.strings.takimi_repair_preview_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (urlBrokenCount > 0) Text(stringResource(KMR.strings.takimi_repair_missing_url, urlBrokenCount))
                        if (deadSourceCount > 0) Text(stringResource(KMR.strings.takimi_repair_missing_source, deadSourceCount))
                        if (notFoundHintCount > 0) Text(stringResource(KMR.strings.takimi_repair_not_found_hint, notFoundHintCount))
                        if (loginCount > 0) Text(stringResource(KMR.strings.takimi_repair_login, loginCount))
                        if (restrictedCount > 0) Text(stringResource(KMR.strings.takimi_repair_restricted, restrictedCount))
                        if (emptyCount > 0) Text(stringResource(KMR.strings.takimi_repair_empty, emptyCount))
                        val otherCount = tempCount - loginCount - notFoundHintCount - restrictedCount - emptyCount
                        if (otherCount > 0) Text(stringResource(KMR.strings.takimi_repair_other, otherCount))
                        if (urlBrokenCount > 0) {
                            RepairOption(stringResource(KMR.strings.takimi_repair_same_source_only), sameSourceOnly) {
                                repairScope = if (it) RepairScope.SAME_SOURCE_ONLY else RepairScope.DEFAULT
                            }
                        }
                        if (tempCount > 0 && !sameSourceOnly) {
                            RepairOption(
                                label = stringResource(KMR.strings.takimi_repair_optional),
                                checked = repairScope == RepairScope.INCLUDE_TEMPORARY,
                            ) {
                                repairScope = if (it) RepairScope.INCLUDE_TEMPORARY else RepairScope.DEFAULT
                            }
                        }
                        Text(
                            text = stringResource(KMR.strings.takimi_repair_targets, targetsToScan.size),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }

                // KMK <--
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
                    // KMK -->
                    val unmatchedCount = progressTotal - foundCount
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Найдено: $foundCount • Останутся как есть: $unmatchedCount",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        val omitted = progressTotal - results.size
                        if (omitted > 0) {
                            Text(stringResource(KMR.strings.takimi_repair_omitted, omitted), style = MaterialTheme.typography.bodySmall)
                        }
                        HorizontalDivider()
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 320.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            items(results.size, key = { results[it].reviewedError.id }) { idx ->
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
                                    // KMK <--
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
                                            // KMK -->
                                            row.conflict?.let {
                                                Text(
                                                    stringResource(KMR.strings.transfer_conflict, it.chapters, it.partial),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.error,
                                                )
                                            }
                                            // KMK <--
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
                    // KMK -->
                    Column(horizontalAlignment = Alignment.End) {
                        if (reviewingConflicts) {
                            TextButton(enabled = selectedCount > 0, onClick = { showNumbers = true }) {
                                Text(stringResource(KMR.strings.transfer_by_number))
                            }
                        }
                        TextButton(enabled = selectedCount > 0, onClick = { applySelected() }) {
                            Text(if (reviewingConflicts) stringResource(KMR.strings.transfer_copy_conflicts, selectedCount) else "Применить ($selectedCount)")
                        }
                    }
                    // KMK <--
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
