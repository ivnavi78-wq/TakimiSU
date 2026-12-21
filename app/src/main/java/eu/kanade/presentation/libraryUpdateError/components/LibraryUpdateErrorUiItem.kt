package eu.kanade.presentation.libraryUpdateError.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue.EndToStart
import androidx.compose.material3.SwipeToDismissBoxValue.Settled
import androidx.compose.material3.SwipeToDismissBoxValue.StartToEnd
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.animateItemFastScroll
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorItem
import eu.kanade.tachiyomi.ui.libraryUpdateError.snapshot
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.libraryUpdateError.interactor.GetLibraryUpdateErrors
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateErrorWithRelations
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.selectedBackground
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import androidx.compose.ui.semantics.selected as rowSelected
import tachiyomi.core.common.i18n.stringResource as contextString

internal fun LazyListScope.libraryUpdateErrorUiItems(
    uiModels: List<LibraryUpdateErrorUiModel>,
    bySource: Boolean,
    onToggle: (Long) -> Unit,
    selectionMode: Boolean,
    onErrorSelected: (LibraryUpdateErrorItem, Boolean, Boolean) -> Unit,
    onClick: (LibraryUpdateErrorItem) -> Unit,
    onClickCover: (LibraryUpdateErrorItem) -> Unit,
    // KMK -->
    onDelete: (LibraryUpdateErrorItem) -> Unit,
    // KMK <--
    // KMK -->
    onRepair: (List<LibraryUpdateErrorItem>) -> Unit,
    // KMK <--
) {
    uiModels.forEach { uiModel ->
        when (uiModel) {
            is LibraryUpdateErrorUiModel.Header -> {
                stickyHeader(
                    key = "$STICKY_HEADER_KEY_PREFIX-errorHeader-$bySource-${uiModel.id}",
                    contentType = "header",
                ) {
                    TakimiErrorGroupHeader(
                        modifier = Modifier.animateItemFastScroll(),
                        errorMessage = uiModel.errorMessage,
                        count = uiModel.entries.size,
                        expanded = uiModel.expanded,
                        onToggle = { onToggle(uiModel.id) },
                        selectionMode = selectionMode,
                    )
                }
            }
            // KMK --> Only the compact heading sticks. Large controls can scroll out of the way.
            is LibraryUpdateErrorUiModel.Actions -> {
                val header = uiModel.header
                item(key = "error-actions-$bySource-${header.id}", contentType = "actions") {
                    TakimiErrorGroupActions(
                        groupItems = header.entries,
                        loginItems = header.login,
                        repairCount = header.repair.size,
                        onRepair = { onRepair(header.repair) },
                    )
                }
            }
            // KMK <--
            is LibraryUpdateErrorUiModel.Item -> {
                item(
                    // KMK --> A replacement must not inherit a previous swipe or pending pointer.
                    key = with(uiModel.item.error) { "error-$errorId-$mangaId-$messageId-$lastUpdate" },
                    // KMK <--
                    contentType = "item",
                ) {
                    val libraryUpdateErrorItem = uiModel.item
                    LibraryUpdateErrorUiItem(
                        modifier = Modifier.animateItemFastScroll(),
                        error = libraryUpdateErrorItem.error,
                        mangaCover = libraryUpdateErrorItem.mangaCover,
                        sourceName = uiModel.detail,
                        selected = libraryUpdateErrorItem.selected,
                        onClick = {
                            when {
                                selectionMode -> onErrorSelected(
                                    libraryUpdateErrorItem,
                                    !libraryUpdateErrorItem.selected,
                                    false,
                                )

                                else -> onClick(libraryUpdateErrorItem)
                            }
                        },
                        onLongClick = {
                            onErrorSelected(
                                libraryUpdateErrorItem,
                                !libraryUpdateErrorItem.selected,
                                true,
                            )
                        },
                        onClickCover = { onClickCover(libraryUpdateErrorItem) }.takeIf { !selectionMode },
                        // KMK -->
                        selectionMode = selectionMode,
                        onSwipe = { onDelete(libraryUpdateErrorItem) },
                        // KMK <--
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryUpdateErrorUiItem(
    modifier: Modifier,
    error: LibraryUpdateErrorWithRelations,
    mangaCover: tachiyomi.domain.manga.model.MangaCover,
    sourceName: String,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onClickCover: (() -> Unit)?,
    // KMK -->
    selectionMode: Boolean,
    // KMK <--
    onSwipe: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current

    // KMK -->
    val deleteLabel = stringResource(KMR.strings.error_log_remove_confirm)
    val selectLabel = stringResource(if (selected) KMR.strings.error_log_unselect_row else KMR.strings.error_log_select_row)
    val openLabel = stringResource(KMR.strings.error_log_open_transfer)
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = {
            // The DB subscription is the sole authority for removing rows. Cancel and failed deletes stay visible.
            if (it != Settled) onSwipe()
            false
        },
        // KMK <--
        // Set threshold to 25% of the width
        positionalThreshold = { totalDistance -> totalDistance * 0.25f },
    )

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        backgroundContent = { DismissBackground(dismissState) },
        // KMK -->
        enableDismissFromStartToEnd = !selectionMode,
        enableDismissFromEndToStart = !selectionMode,
        // KMK <--
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.background)
                .selectedBackground(selected)
                // KMK -->
                .semantics {
                    if (selectionMode) {
                        rowSelected = selected
                    } else {
                        customActions = listOf(
                            CustomAccessibilityAction(deleteLabel) {
                                onSwipe()
                                true
                            },
                        )
                    }
                }
                .combinedClickable(
                    role = Role.Button,
                    onClickLabel = if (selectionMode) selectLabel else openLabel,
                    onLongClickLabel = selectLabel,
                    // KMK <--
                    onClick = onClick,
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onLongClick()
                    },
                )
                .padding(horizontal = MaterialTheme.padding.medium),
            verticalAlignment = Alignment.Top,
        ) {
            MangaCover.Square(
                modifier = Modifier
                    .padding(vertical = 6.dp)
                    .height(48.dp),
                data = mangaCover,
                // KMK -->
                contentDescription = if (selectionMode) "" else stringResource(KMR.strings.error_log_open_title, error.mangaTitle),
                // KMK <--
                onClick = onClickCover,
            )

            Column(
                modifier = Modifier
                    .padding(horizontal = MaterialTheme.padding.medium, vertical = 5.dp)
                    .weight(1f),
            ) {
                Text(
                    text = error.mangaTitle,
                    style = MaterialTheme.typography.bodyMedium,
                    overflow = TextOverflow.Visible,
                )

                Row(modifier = Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = sourceName,
                        style = MaterialTheme.typography.bodySmall,
                        // KMK -->
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 3,
                        modifier = Modifier.weight(weight = 1f, fill = false),
                        // KMK <--
                    )
                }
            }
        }
    }
}

@Composable
fun DismissBackground(dismissState: SwipeToDismissBoxState) {
    val direction = dismissState.dismissDirection
    val targetState = dismissState.targetValue

    val backgroundColor by animateColorAsState(
        when (direction) {
            Settled ->
                MaterialTheme.colorScheme.surface
            StartToEnd ->
                MaterialTheme.colorScheme.errorContainer
                    .copy(alpha = if (targetState == Settled) 0.45f else 1f)
            EndToStart ->
                MaterialTheme.colorScheme.errorContainer
                    .copy(alpha = if (targetState == Settled) 0.45f else 1f)
        },
    )
    val alignment = when (direction) {
        StartToEnd -> Alignment.CenterStart
        EndToStart -> Alignment.CenterEnd
        else -> Alignment.Center
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(backgroundColor)
            .padding(horizontal = 20.dp),
        contentAlignment = alignment,
    ) {
        Icon(
            imageVector = Icons.Outlined.Delete,
            // KMK --> The foreground exposes a named accessibility action.
            contentDescription = null,
            // KMK <--
            tint = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun TakimiErrorGroupHeader(
    modifier: Modifier,
    errorMessage: String,
    count: Int,
    expanded: Boolean,
    onToggle: () -> Unit,
    selectionMode: Boolean,
) {
    // KMK -->
    val expandedLabel = stringResource(if (expanded) KMR.strings.error_log_expanded else KMR.strings.error_log_collapsed)
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = !selectionMode, role = Role.Button, onClick = onToggle)
                .semantics {
                    heading()
                    stateDescription = expandedLabel
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                errorMessage,
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(count.toString(), modifier = Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.titleMedium)
            Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
        }
    }
}

@Composable
private fun TakimiErrorGroupActions(
    groupItems: List<LibraryUpdateErrorItem>,
    loginItems: List<LibraryUpdateErrorItem>,
    repairCount: Int,
    onRepair: () -> Unit,
) {
    // KMK <--
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // KMK -->
    val groupMangaIds = remember(groupItems) { groupItems.map { it.error.mangaId }.distinct() }
    val singleSource = remember(groupItems) { groupItems.map { it.error.mangaSource }.distinct().singleOrNull() }
    var submitting by remember(groupMangaIds) { mutableStateOf(false) }
    // KMK <--
    // KMK -->
    fun retry(rows: List<LibraryUpdateErrorItem>) {
        if (submitting) return
        submitting = true
        scope.launch {
            try {
                val ids = rows.map { it.error.mangaId }.toSet()
                val current = withIOContext { Injekt.get<GetLibraryUpdateErrors>().snapshot(ids) }
                if (rows.any { it.error.snapshot() != current[it.error.mangaId] }) {
                    context.toast(KMR.strings.takimi_update_retry_changed)
                } else if (LibraryUpdateJob.startNow(context = context, mangaIds = ids.toList())) {
                    context.toast(context.contextString(KMR.strings.takimi_update_retry_started, ids.size))
                } else {
                    context.toast(MR.strings.update_already_running)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                context.toast(KMR.strings.takimi_update_start_failed)
            } finally {
                submitting = false
            }
        }
    }
    // KMK <--

    // KMK -->
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilledTonalButton(enabled = !submitting, onClick = { retry(groupItems) }) {
            Text(stringResource(KMR.strings.takimi_update_retry_group, groupMangaIds.size))
        }
        if (loginItems.isNotEmpty() && loginItems.size < groupItems.size) {
            TextButton(enabled = !submitting, onClick = { retry(loginItems) }) {
                Text(stringResource(KMR.strings.takimi_update_retry_login, loginItems.size))
            }
        }
        if (repairCount > 0) {
            TextButton(onClick = onRepair) {
                Text(stringResource(KMR.strings.takimi_update_repair_group, repairCount))
            }
        }
        if (singleSource != null) {
            TextButton(
                onClick = {
                    scope.launch {
                        try {
                            val source = withIOContext { Injekt.get<SourceManager>().get(singleSource) as? HttpSource }
                            if (source == null || source.baseUrl.isBlank()) {
                                context.toast(KMR.strings.takimi_update_site_missing)
                            } else {
                                context.startActivity(WebViewActivity.newIntent(context, source.baseUrl, source.id, source.name))
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            context.toast(KMR.strings.takimi_update_site_missing)
                        }
                    }
                },
            ) { Text(stringResource(KMR.strings.takimi_update_open_site)) }
        }
    }
    // KMK <--
}

sealed class LibraryUpdateErrorUiModel {

    data class Header(
        val id: Long,
        val errorMessage: String,
        val entries: List<LibraryUpdateErrorItem>,
        val expanded: Boolean,
        // KMK -->
        val repair: List<LibraryUpdateErrorItem>,
        val login: List<LibraryUpdateErrorItem>,
        // KMK <--
    ) : LibraryUpdateErrorUiModel()

    // KMK -->
    data class Actions(val header: Header) : LibraryUpdateErrorUiModel()
    // KMK <--

    data class Item(val item: LibraryUpdateErrorItem, val detail: String) : LibraryUpdateErrorUiModel()
}
