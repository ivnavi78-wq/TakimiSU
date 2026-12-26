package eu.kanade.presentation.libraryUpdateError

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.ZeroCornerSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.VerticalAlignBottom
import androidx.compose.material.icons.outlined.VerticalAlignTop
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.libraryUpdateError.components.LibraryUpdateErrorUiModel
import eu.kanade.presentation.libraryUpdateError.components.libraryUpdateErrorUiItems
import eu.kanade.presentation.manga.components.Button
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorItem
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreenState
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import kotlin.time.Duration.Companion.seconds

@Composable
fun LibraryUpdateErrorScreen(
    state: LibraryUpdateErrorScreenState,
    onGroupingChange: (Boolean) -> Unit,
    onClick: (LibraryUpdateErrorItem) -> Unit,
    onClickCover: (LibraryUpdateErrorItem) -> Unit,
    onMultiMigrateClicked: () -> Unit,
    onSelectAll: (Boolean) -> Unit,
    onInvertSelection: () -> Unit,
    // KMK -->
    onDelete: (List<LibraryUpdateErrorItem>) -> Unit,
    // KMK <--
    onErrorSelected: (LibraryUpdateErrorItem, Boolean, Boolean) -> Unit,
    // KMK -->
    onSmartRepairClicked: (List<LibraryUpdateErrorItem>) -> Unit,
    // KMK <--
    navigateUp: () -> Unit,
) {
    BackHandler(enabled = state.selectionMode, onBack = { onSelectAll(false) })

    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()

    var collapsed by remember(state.bySource) { mutableStateOf(emptySet<Long>()) }
    // KMK -->
    val unknownError = stringResource(MR.strings.unknown_error)
    val notFoundHint = stringResource(KMR.strings.error_log_not_found_hint)
    val uiModels = remember(state, collapsed, unknownError, notFoundHint) {
        state.getUiModel(collapsed, unknownError, notFoundHint)
    }
    // KMK <--
    val headerIndexes = remember(uiModels) {
        uiModels.withIndex()
            .filter { it.value is LibraryUpdateErrorUiModel.Header }
            .map { it.index }
    }

    val enableScrollToTop by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0
        }
    }

    val enableScrollToBottom by remember(listState) {
        derivedStateOf {
            listState.canScrollForward
        }
    }

    val enableScrollToPrevious by remember(headerIndexes, listState) {
        derivedStateOf {
            headerIndexes.any { it < listState.firstVisibleItemIndex }
        }
    }
    val enableScrollToNext by remember(headerIndexes, listState) {
        derivedStateOf {
            headerIndexes.any { it > listState.firstVisibleItemIndex }
        }
    }

    val jumpTo: (Int) -> Unit = { index -> scope.launch { listState.scrollToItem(index.coerceAtLeast(0)) } }
    val previousGroup = { jumpTo(headerIndexes.lastOrNull { it < listState.firstVisibleItemIndex } ?: 0) }
    val nextGroup = { jumpTo(headerIndexes.firstOrNull { it > listState.firstVisibleItemIndex } ?: uiModels.lastIndex) }

    Scaffold(
        topBar = { scrollBehavior ->
            LibraryUpdateErrorAppBar(
                title = stringResource(KMR.strings.error_log_title),
                subtitle = stringResource(
                    KMR.strings.error_log_summary,
                    state.items.distinctBy { it.error.mangaId }.size,
                    state.items.distinctBy { it.error.mangaSource }.size,
                ),
                jumpActions = persistentListOf(
                    AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_top)) { jumpTo(0) },
                    AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_previous), previousGroup),
                    AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_next), nextGroup),
                    AppBar.OverflowAction(stringResource(KMR.strings.action_scroll_to_bottom)) { jumpTo(uiModels.lastIndex) },
                ),
                bySource = state.bySource,
                onGroupingChange = onGroupingChange,
                itemCnt = state.items.size,
                navigateUp = navigateUp,
                selectedCount = state.selected.size,
                onClickUnselectAll = { onSelectAll(false) },
                onClickSelectAll = { onSelectAll(true) },
                onClickInvertSelection = onInvertSelection,
                // KMK -->
                onClickDeleteErrors = { onDelete(state.selected) },
                // KMK <--
                // KMK -->
                onSmartRepairClicked = { onSmartRepairClicked(state.selected) },
                // KMK <--
                scrollBehavior = scrollBehavior,
            )
        },
        bottomBar = {
            if (!state.selectionMode && state.items.isNotEmpty()) {
                androidx.compose.material3.Button(
                    // KMK -->
                    onClick = { onSmartRepairClicked(state.items) },
                    // KMK <--
                    modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                ) { Text(stringResource(KMR.strings.error_log_radar)) }
            }
            if (state.selectionMode) {
                LibraryUpdateErrorBottomBar(
                    selected = state.selected,
                    onMultiMigrateClicked = onMultiMigrateClicked,
                    enableScrollToTop = enableScrollToTop,
                    enableScrollToBottom = enableScrollToBottom,
                    scrollToTop = { jumpTo(0) },
                    scrollToBottom = { jumpTo(uiModels.lastIndex) },
                    enableScrollToPrevious = enableScrollToTop && enableScrollToPrevious,
                    enableScrollToNext = enableScrollToBottom && enableScrollToNext,
                    scrollToPrevious = previousGroup,
                    scrollToNext = nextGroup,
                )
            }
        },
    ) { contentPadding ->
        when {
            state.isLoading -> LoadingScreen(modifier = Modifier.padding(contentPadding))
            state.items.isEmpty() -> EmptyScreen(
                message = stringResource(KMR.strings.info_empty_library_update_errors),
                modifier = Modifier.padding(contentPadding),
            )

            else -> {
                FastScrollLazyColumn(
                    // Using modifier instead of contentPadding so we can use stickyHeader
                    modifier = Modifier.padding(contentPadding),
                    state = listState,
                ) {
                    libraryUpdateErrorUiItems(
                        uiModels = uiModels,
                        bySource = state.bySource,
                        onToggle = { id -> collapsed = if (id in collapsed) collapsed - id else collapsed + id },
                        selectionMode = state.selectionMode,
                        onErrorSelected = onErrorSelected,
                        onClick = onClick,
                        onClickCover = onClickCover,
                        // KMK -->
                        onDelete = { onDelete(listOf(it)) },
                        // KMK <--
                        // KMK -->
                        onRepair = onSmartRepairClicked,
                        // KMK <--
                    )
                }
            }
        }
    }
}

@Composable
private fun LibraryUpdateErrorBottomBar(
    modifier: Modifier = Modifier,
    selected: List<LibraryUpdateErrorItem>,
    onMultiMigrateClicked: () -> Unit,
    enableScrollToTop: Boolean,
    enableScrollToBottom: Boolean,
    scrollToTop: () -> Unit,
    scrollToBottom: () -> Unit,
    enableScrollToPrevious: Boolean,
    enableScrollToNext: Boolean,
    scrollToPrevious: () -> Unit,
    scrollToNext: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val animatedElevation by animateDpAsState(
        targetValue = if (selected.isNotEmpty()) 3.dp else 0.dp,
        label = "elevation",
    )
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large.copy(
            bottomEnd = ZeroCornerSize,
            bottomStart = ZeroCornerSize,
        ),
        color = MaterialTheme.colorScheme.surfaceColorAtElevation(
            elevation = animatedElevation,
        ),
    ) {
        val haptic = LocalHapticFeedback.current
        val confirm = remember { mutableStateListOf(false, false, false, false, false) }
        var resetJob by remember { mutableStateOf<Job?>(null) }
        val onLongClickItem: (Int) -> Unit = { toConfirmIndex ->
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            confirm.indices.forEach { i -> confirm[i] = i == toConfirmIndex }
            resetJob?.cancel()
            resetJob = scope.launch {
                delay(1.seconds)
                if (isActive) confirm[toConfirmIndex] = false
            }
        }
        Row(
            modifier = Modifier
                .padding(
                    WindowInsets.navigationBars
                        .only(WindowInsetsSides.Bottom)
                        .asPaddingValues(),
                )
                .padding(horizontal = 8.dp, vertical = 12.dp),
        ) {
            Button(
                title = stringResource(KMR.strings.action_scroll_to_top),
                icon = Icons.Outlined.VerticalAlignTop,
                toConfirm = confirm[0],
                onLongClick = { onLongClickItem(0) },
                onClick = if (enableScrollToTop) {
                    scrollToTop
                } else {
                    {}
                },
                enabled = enableScrollToTop,
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_previous),
                icon = Icons.Outlined.ArrowUpward,
                toConfirm = confirm[1],
                onLongClick = { onLongClickItem(1) },
                onClick = if (enableScrollToPrevious) {
                    scrollToPrevious
                } else {
                    {}
                },
                enabled = enableScrollToPrevious,
            )
            Button(
                title = stringResource(MR.strings.migrate),
                icon = Icons.Outlined.FindReplace,
                toConfirm = confirm[2],
                onLongClick = { onLongClickItem(2) },
                onClick = if (selected.isNotEmpty()) {
                    onMultiMigrateClicked
                } else {
                    {}
                },
                enabled = selected.isNotEmpty(),
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_next),
                icon = Icons.Outlined.ArrowDownward,
                toConfirm = confirm[3],
                onLongClick = { onLongClickItem(3) },
                onClick = if (enableScrollToNext) {
                    scrollToNext
                } else {
                    {}
                },
                enabled = enableScrollToNext,
            )
            Button(
                title = stringResource(KMR.strings.action_scroll_to_bottom),
                icon = Icons.Outlined.VerticalAlignBottom,
                toConfirm = confirm[4],
                onLongClick = { onLongClickItem(4) },
                onClick = if (enableScrollToBottom) {
                    scrollToBottom
                } else {
                    {}
                },
                enabled = enableScrollToBottom,
            )
        }
    }
}

@Composable
private fun LibraryUpdateErrorAppBar(
    title: String,
    subtitle: String,
    jumpActions: kotlinx.collections.immutable.PersistentList<AppBar.OverflowAction>,
    bySource: Boolean,
    onGroupingChange: (Boolean) -> Unit,
    itemCnt: Int,
    navigateUp: () -> Unit,
    selectedCount: Int,
    onClickUnselectAll: () -> Unit,
    onClickSelectAll: () -> Unit,
    onClickInvertSelection: () -> Unit,
    onClickDeleteErrors: () -> Unit,
    onSmartRepairClicked: () -> Unit,
    scrollBehavior: TopAppBarScrollBehavior,
) {
    AppBar(
        title = title,
        subtitle = subtitle,
        navigateUp = navigateUp,
        actions = {
            if (itemCnt > 0) {
                AppBarActions(
                    persistentListOf(
                        AppBar.OverflowAction(
                            title = stringResource(if (bySource) KMR.strings.error_log_by_message else KMR.strings.error_log_by_source),
                            onClick = { onGroupingChange(!bySource) },
                        ),
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_select_all),
                            onClick = onClickSelectAll,
                        ),
                    ).addAll(jumpActions),
                )
            }
        },
        actionModeCounter = selectedCount,
        onCancelActionMode = onClickUnselectAll,
        actionModeActions = {
            AppBarActions(
                persistentListOf(
                    AppBar.Action(
                        // KMK -->
                        title = stringResource(KMR.strings.error_log_repair_selected),
                        // KMK <--
                        icon = Icons.Outlined.Build,
                        onClick = onSmartRepairClicked,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_delete),
                        icon = Icons.Outlined.DeleteOutline,
                        onClick = onClickDeleteErrors,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_all),
                        icon = Icons.Outlined.SelectAll,
                        onClick = onClickSelectAll,
                    ),
                    AppBar.Action(
                        title = stringResource(MR.strings.action_select_inverse),
                        icon = Icons.Outlined.FlipToBack,
                        onClick = onClickInvertSelection,
                    ),
                ),
            )
        },
        scrollBehavior = scrollBehavior,
    )
}
