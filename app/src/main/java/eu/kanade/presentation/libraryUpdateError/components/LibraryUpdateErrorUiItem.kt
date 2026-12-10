package eu.kanade.presentation.libraryUpdateError.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue.EndToStart
import androidx.compose.material3.SwipeToDismissBoxValue.Settled
import androidx.compose.material3.SwipeToDismissBoxValue.StartToEnd
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.animateItemFastScroll
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorItem
import eu.kanade.tachiyomi.ui.libraryUpdateError.TakimiErrorRepairDialog
import eu.kanade.tachiyomi.ui.manga.RadarErrorCategory
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateErrorWithRelations
import tachiyomi.domain.libraryUpdateErrorMessage.model.LibraryUpdateErrorMessage
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.Scroller.STICKY_HEADER_KEY_PREFIX
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import tachiyomi.presentation.core.util.selectedBackground
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

internal fun LazyListScope.libraryUpdateErrorUiItems(
    uiModels: List<LibraryUpdateErrorUiModel>,
    bySource: Boolean,
    onToggle: (Long) -> Unit,
    selectionMode: Boolean,
    onErrorSelected: (LibraryUpdateErrorItem, Boolean, Boolean) -> Unit,
    onClick: (LibraryUpdateErrorItem) -> Unit,
    onClickCover: (LibraryUpdateErrorItem) -> Unit,
    onDelete: (Long) -> Unit,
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
                        bySource = bySource,
                        onToggle = { onToggle(uiModel.id) },
                        groupItems = uiModel.entries,
                        selectionMode = selectionMode,
                    )
                }
            }
            is LibraryUpdateErrorUiModel.Item -> {
                item(
                    key = "error-${uiModel.item.error.errorId}-${uiModel.item.error.mangaId}",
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
                        onSwipe = { onDelete(libraryUpdateErrorItem.error.errorId) },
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
    onSwipe: () -> Unit,
) {
    val haptic = LocalHapticFeedback.current

    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = {
            when (it) {
                StartToEnd -> onSwipe()
                EndToStart -> onSwipe()
                else -> {}
            }
            return@rememberSwipeToDismissBoxState true
        },
        // Set threshold to 25% of the width
        positionalThreshold = { totalDistance -> totalDistance * 0.25f },
    )

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        backgroundContent = { DismissBackground(dismissState) },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainer)
                .selectedBackground(selected)
                .combinedClickable(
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
                        overflow = TextOverflow.Visible,
                        maxLines = 3,
                        modifier = Modifier
                            .secondaryItemAlpha()
                            .weight(weight = 1f, fill = false),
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
            contentDescription = stringResource(MR.strings.action_delete),
            tint = MaterialTheme.colorScheme.onErrorContainer,
        )
    }
}

@Composable
private fun TakimiErrorGroupHeader(
    modifier: Modifier,
    errorMessage: String,
    count: Int,
    bySource: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    groupItems: List<LibraryUpdateErrorItem>,
    selectionMode: Boolean,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val groupMangaIds = groupItems.map { it.error.mangaId }.distinct()
    val lowMsg = errorMessage.lowercase()
    val errorCat = SourceRadar.classifyErrorMessage(errorMessage)
    val showSmartRepair = errorCat == RadarErrorCategory.URL_OR_404 ||
        errorCat == RadarErrorCategory.DEAD_OR_MISSING_SOURCE
    var showGroupRepair by remember(errorMessage) { mutableStateOf(false) }
    val showWebView = "webview" in lowMsg ||
        "авториз" in lowMsg ||
        "войдит" in lowMsg ||
        "login" in lowMsg ||
        "logged in" in lowMsg ||
        "cloudflare" in lowMsg ||
        "captcha" in lowMsg ||
        "401" in lowMsg ||
        "403" in lowMsg ||
        "502" in lowMsg ||
        "503" in lowMsg ||
        "504" in lowMsg ||
        "таймаут" in lowMsg ||
        "timeout" in lowMsg ||
        "предохранител" in lowMsg

    Surface(
        modifier = modifier.fillMaxWidth(),
        tonalElevation = 1.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh)
                    .clickable(enabled = !selectionMode, onClick = onToggle)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("$errorMessage · $count", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
            }
            if (!bySource && expanded && !selectionMode && groupMangaIds.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.55f)),
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                        modifier = Modifier.clickable {
                            // KMK -->
                            scope.launch {
                                try {
                                    val started = LibraryUpdateJob.startNow(
                                        context = context,
                                        mangaIds = groupMangaIds,
                                    )
                                    context.toast(
                                        if (started) {
                                            "Обновляем группу (${groupMangaIds.size})..."
                                        } else {
                                            "Обновление библиотеки уже выполняется"
                                        },
                                    )
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    context.toast(KMR.strings.takimi_update_start_failed)
                                }
                            }
                            // KMK <--
                        },
                    ) {
                        Text(
                            text = "↻ Повторить группу (${groupMangaIds.size})",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        )
                    }

                    if (showSmartRepair) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.65f)),
                            color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.12f),
                            modifier = Modifier.clickable { showGroupRepair = true },
                        ) {
                            Text(
                                text = "🔧 Починить (${groupMangaIds.size})",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }

                    if (showWebView) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.6f)),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
                            modifier = Modifier.clickable {
                                val firstId = groupMangaIds.firstOrNull() ?: return@clickable
                                scope.launch {
                                    val target = withIOContext {
                                        val manga = Injekt.get<GetManga>().await(firstId) ?: return@withIOContext null
                                        val source = Injekt.get<SourceManager>().get(manga.source) as? HttpSource
                                            ?: return@withIOContext null
                                        Triple(source.baseUrl, source.id, source.name)
                                    }
                                    if (target != null && target.first.isNotBlank()) {
                                        context.startActivity(
                                            WebViewActivity.newIntent(
                                                context = context,
                                                url = target.first,
                                                sourceId = target.second,
                                                title = target.third,
                                            ),
                                        )
                                    } else {
                                        context.toast("Источник не поддерживает WebView")
                                    }
                                }
                            },
                        ) {
                            Text(
                                text = "WebView",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }

    if (showGroupRepair && groupItems.isNotEmpty()) {
        val groupMsgs = remember(groupItems, errorMessage) {
            groupItems.map { it.error.messageId }.distinct().map { LibraryUpdateErrorMessage(it, errorMessage) }
        }
        TakimiErrorRepairDialog(
            items = groupItems,
            messages = groupMsgs,
            fromManualSelection = true,
            onDismiss = { showGroupRepair = false },
        )
    }
}

sealed class LibraryUpdateErrorUiModel {

    data class Header(
        val id: Long,
        val errorMessage: String,
        val entries: List<LibraryUpdateErrorItem>,
        val expanded: Boolean,
    ) : LibraryUpdateErrorUiModel()

    data class Item(val item: LibraryUpdateErrorItem, val detail: String) : LibraryUpdateErrorUiModel()
}
