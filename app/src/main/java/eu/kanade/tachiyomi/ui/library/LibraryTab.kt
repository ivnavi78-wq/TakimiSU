package eu.kanade.tachiyomi.ui.library

import androidx.activity.compose.BackHandler
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastAny
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.category.components.ChangeCategoryDialog
import eu.kanade.presentation.library.DeleteLibraryMangaDialog
import eu.kanade.presentation.library.LibrarySettingsDialog
import eu.kanade.presentation.library.ResetInfoMangaDialog
import eu.kanade.presentation.library.SmartShelvesDialog
import eu.kanade.presentation.library.components.LibraryContent
import eu.kanade.presentation.library.components.LibraryToolbar
import eu.kanade.presentation.library.components.LibraryUpdateDetailsDialog
import eu.kanade.presentation.library.components.SyncFavoritesConfirmDialog
import eu.kanade.presentation.library.components.SyncFavoritesProgressDialog
import eu.kanade.presentation.library.components.SyncFavoritesWarningDialog
import eu.kanade.presentation.manga.components.LibraryBottomActionMenu
import eu.kanade.presentation.more.onboarding.GETTING_STARTED_URL
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connections.discord.DiscordScreen
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.TakimiDownloadCleaner
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.data.library.liveLibraryUpdate
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.util.system.toast
import exh.favorites.FavoritesSyncStatus
import exh.recs.RecommendsScreen
import exh.recs.batch.RecommendationSearchBottomSheetDialog
import exh.recs.batch.RecommendationSearchProgressDialog
import exh.recs.batch.SearchStatus
import exh.source.MERGED_SOURCE_ID
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.toPersistentList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import mihon.feature.migration.config.MigrationConfigScreen
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.library.model.LibraryGroup
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data object LibraryTab : Tab {
    private fun readResolve(): Any = LibraryTab

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_library_enter)
            return TabOptions(
                index = 0u,
                title = stringResource(MR.strings.label_library),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        requestOpenSettingsSheet()
    }

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val haptic = LocalHapticFeedback.current

        val screenModel = rememberScreenModel { LibraryScreenModel() }
        val settingsScreenModel = rememberScreenModel { LibrarySettingsScreenModel() }
        val state by screenModel.state.collectAsState()

        val snackbarHostState = remember { SnackbarHostState() }
        // TakimiSU -->
        remember {
            TakimiDownloadCleaner.triggerAutoCleanupIfNeeded()
            true
        }
        var showMarathonDialog by remember { mutableStateOf(false) }
        val liveUpdateRunning by liveLibraryUpdate.running.collectAsState()
        // KMK --> A short/empty run can finish between Boolean running emissions.
        val lastUpdateResult by liveLibraryUpdate.result.collectAsState()
        // KMK <--
        var showUpdateDetails by remember { mutableStateOf(false) }
        if (showUpdateDetails) {
            LibraryUpdateDetailsDialog(onDismissRequest = { showUpdateDetails = false })
        }
        // TakimiSU <--

        // KMK -->
        suspend fun refreshLibrary(category: Category?, chaptersOnly: Boolean = false): Boolean {
            return try {
                // TakimiSU -->
                if (category != null && category.id == -9901L) {
                    val startedBatch = SourceRadar.startBatchScan()
                    scope.launch {
                        snackbarHostState.showSnackbar(
                            if (startedBatch) {
                                "Радар: запущена фоновая проверка (0–1 непрочитанных)"
                            } else {
                                "Радар: фоновая проверка уже выполняется"
                            },
                        )
                    }
                    false
                } else if (category != null && (isSmartShelfCategory(category.id) || category.id == -9902L)) {
                    val smartMangaIds = state.getItemsForCategory(category).map { it.id }.distinct()
                    if (smartMangaIds.isEmpty()) {
                        scope.launch {
                            snackbarHostState.showSnackbar(
                                context.stringResource(MR.strings.information_no_entries_found),
                            )
                        }
                        false
                    } else {
                        val started = LibraryUpdateJob.startNow(
                            context = context,
                            mangaIds = smartMangaIds,
                            target = LibraryUpdateJob.Target.CHAPTERS,
                        )
                        scope.launch {
                            val msgRes = if (started) MR.strings.updating_category else MR.strings.update_already_running
                            snackbarHostState.showSnackbar(context.stringResource(msgRes))
                        }
                        started
                    }
                } else {
                    // SY -->
                    val started = LibraryUpdateJob.startNow(
                        context = context,
                        chaptersOnly = chaptersOnly,
                        category = if (state.groupType == LibraryGroup.BY_DEFAULT) category else null,
                        group = if (category == null) LibraryGroup.BY_DEFAULT else state.groupType,
                        groupExtra = when (state.groupType) {
                            LibraryGroup.BY_DEFAULT -> null
                            LibraryGroup.BY_SOURCE, LibraryGroup.BY_TRACK_STATUS -> category?.id?.toString()
                            LibraryGroup.BY_STATUS -> category?.id?.minus(1)?.toString()
                            else -> null
                        },
                    )
                    // SY <--
                    scope.launch {
                        val msgRes = when {
                            !started -> MR.strings.update_already_running
                            category != null -> MR.strings.updating_category
                            else -> MR.strings.updating_library
                        }
                        snackbarHostState.showSnackbar(context.stringResource(msgRes))
                    }
                    started
                }
                // TakimiSU <--
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                scope.launch { snackbarHostState.showSnackbar(context.stringResource(KMR.strings.takimi_update_start_failed)) }
                false
            }
        }
        // KMK <--

        Scaffold(
            topBar = { scrollBehavior ->
                val title = state.getToolbarTitle(
                    defaultTitle = stringResource(MR.strings.label_library),
                    defaultCategoryTitle = stringResource(MR.strings.label_default),
                    page = state.coercedActiveCategoryIndex,
                )
                LibraryToolbar(
                    hasActiveFilters = state.hasActiveFilters,
                    selectedCount = state.selection.size,
                    title = title,
                    onClickUnselectAll = screenModel::clearSelection,
                    onClickSelectAll = screenModel::selectAll,
                    onClickInvertSelection = screenModel::invertSelection,
                    onClickFilter = screenModel::showSettingsDialog,
                    // KMK -->
                    onClickRefresh = { scope.launch { refreshLibrary(state.activeCategory) } },
                    onClickGlobalUpdate = { scope.launch { refreshLibrary(null) } },
                    onClickChaptersOnly = { scope.launch { refreshLibrary(null, chaptersOnly = true) } },
                    // KMK <--
                    onClickOpenRandomManga = {
                        scope.launch {
                            val randomItem = screenModel.getRandomLibraryItemForCurrentCategory()
                            if (randomItem != null) {
                                navigator.push(MangaScreen(randomItem.libraryManga.manga.id))
                            } else {
                                snackbarHostState.showSnackbar(
                                    context.stringResource(MR.strings.information_no_entries_found),
                                )
                            }
                        }
                    },
                    onClickSyncNow = {
                        // KMK -->
                        SyncDataJob.startNow(context, manual = true) {
                            context.toast(SYMR.strings.sync_in_progress)
                        }
                        // KMK <--
                    },
                    // SY -->
                    onClickSyncExh = screenModel::openFavoritesSyncDialog.takeIf { state.showSyncExh },
                    isSyncEnabled = state.isSyncEnabled,
                    // SY <--
                    searchQuery = state.searchQuery,
                    onSearchQueryChange = screenModel::search,
                    onInvalidateDownloadCache = { context ->
                        Injekt.get<DownloadCache>().invalidateCache()
                        context.toast(MR.strings.download_cache_invalidated)
                    },
                    // TakimiSU v2.6a -->
                    onClickOpenMarathon = { showMarathonDialog = true },
                    // KMK --> Keep the final aggregate result reachable until the next run/process exit.
                    onClickUpdateDetails = if (liveUpdateRunning || lastUpdateResult != null) ({ showUpdateDetails = true }) else null,
                    // KMK <--
                    onClickAddCategoryToMarathon = {
                        val activeCat = state.activeCategory
                        val unreadIds = if (activeCat != null) {
                            state.getItemsForCategory(activeCat)
                                .filter { it.libraryManga.unreadCount > 0L }
                                .map { it.libraryManga.manga.id }
                        } else {
                            emptyList()
                        }
                        if (unreadIds.isEmpty()) {
                            context.toast("На текущей полке нет непрочитанных тайтлов")
                        } else {
                            // KMK -->
                            scope.launch {
                                val added = TakimiMarathonStore.enqueueAll(unreadIds)
                                if (added == null) {
                                    context.toast(KMR.strings.takimi_marathon_failed)
                                } else {
                                    context.toast(
                                        if (added > 0) "В Марафон добавлено: $added" else "Все тайтлы полки уже в Марафоне",
                                    )
                                    showMarathonDialog = true
                                }
                            }
                            // KMK <--
                        }
                    },
                    // TakimiSU v2.6a <--
                    // For scroll overlay when no tab
                    scrollBehavior = scrollBehavior.takeIf { !state.showCategoryTabs },
                )
            },
            bottomBar = {
                LibraryBottomActionMenu(
                    visible = state.selectionMode,
                    onChangeCategoryClicked = screenModel::openChangeCategoryDialog,
                    onMarkAsReadClicked = { screenModel.markReadSelection(true) },
                    onMarkAsUnreadClicked = { screenModel.markReadSelection(false) },
                    onDownloadClicked = screenModel::performDownloadAction
                        .takeIf { state.selectedManga.fastAll { !it.isLocal() } },
                    onDeleteClicked = screenModel::openDeleteMangaDialog,
                    onMigrateClicked = {
                        val selection = state
                            // KMK -->
                            .selectedManga
                            .filterNot { it.source == MERGED_SOURCE_ID }
                            .map { it.id }
                        // KMK <--
                        screenModel.clearSelection()
                        // KMK -->
                        if (selection.isEmpty()) {
                            context.toast(SYMR.strings.no_valid_entry)
                        } else {
                            // KMK <--
                            navigator.push(MigrationConfigScreen(selection))
                        }
                    },
                    // TakimiSU -->
                    onRadarScanClicked = {
                        val selection = state.selectedManga
                            .filterNot { it.source == MERGED_SOURCE_ID || it.isLocal() }
                            .map { it.id }
                        screenModel.clearSelection()
                        if (selection.isNotEmpty()) {
                            SourceRadar.startBatchScanForMangaIds(selection)
                        }
                    },
                    selectionPinned = { state.selectedManga.all { TakimiMetadataStore.isPinned(it.id) } },
                    onTogglePinClicked = {
                        val ids = state.selectedManga.map { it.id }
                        screenModel.clearSelection()
                        if (ids.isNotEmpty()) {
                            val pinned = TakimiMetadataStore.togglePinBatch(ids)
                            context.toast(if (pinned) "Закреплено: ${ids.size}" else "Откреплено: ${ids.size}")
                        }
                    },
                    // TakimiSU <--
                    // KMK -->
                    onMergeClicked = {
                        if (state.selection.size == 1) {
                            val manga = state.selectedManga.first()
                            // Invoke merging for this manga
                            screenModel.clearSelection()
                            val smartSearchConfig = SourcesScreen.SmartSearchConfig(manga.title, manga.id)
                            navigator.push(SourcesScreen(smartSearchConfig))
                        } else if (state.selection.isNotEmpty()) {
                            // Invoke multiple merge
                            val selectedManga = state.selectedManga
                            screenModel.clearSelection()
                            scope.launchIO {
                                val mergingMangas = selectedManga.filterNot { it.source == MERGED_SOURCE_ID }
                                val mergedMangaId = screenModel.smartSearchMerge(selectedManga.toPersistentList())
                                snackbarHostState.showSnackbar(context.stringResource(SYMR.strings.entry_merged))
                                if (mergedMangaId != null) {
                                    val result = snackbarHostState.showSnackbar(
                                        message = context.stringResource(KMR.strings.action_remove_merged),
                                        actionLabel = context.stringResource(MR.strings.action_remove),
                                        withDismissAction = true,
                                    )
                                    if (result == SnackbarResult.ActionPerformed) {
                                        screenModel.removeMangas(
                                            mangas = mergingMangas,
                                            deleteFromLibrary = true,
                                            deleteChapters = false,
                                        )
                                    }
                                    navigator.push(MangaScreen(mergedMangaId))
                                } else {
                                    snackbarHostState.showSnackbar(context.stringResource(SYMR.strings.merged_references_invalid))
                                }
                            }
                        } else {
                            screenModel.clearSelection()
                            context.toast(SYMR.strings.no_valid_entry)
                        }
                    },
                    onSelectionUpdateClicked = {
                        scope.launch {
                            try {
                                val started = screenModel.updateSelectedManga()
                                val msgRes = if (started) {
                                    KMR.strings.updating
                                } else {
                                    MR.strings.update_already_running
                                }
                                snackbarHostState.showSnackbar(context.stringResource(msgRes))
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                snackbarHostState.showSnackbar(context.stringResource(KMR.strings.takimi_update_start_failed))
                            }
                        }
                    },
                    // KMK <--
                    // SY -->
                    onClickCleanTitles = screenModel::cleanTitles.takeIf { state.showCleanTitles },
                    onClickCollectRecommendations = screenModel::showRecommendationSearchDialog.takeIf { state.selection.size > 1 },
                    onClickAddToMangaDex = screenModel::syncMangaToDex.takeIf { state.showAddToMangadex },
                    // KMK -->
                    // onClickResetInfo = screenModel::resetInfo.takeIf { state.showResetInfo },
                    onClickResetInfo = screenModel::openResetInfoMangaDialog.takeIf { state.showResetInfo },
                    // KMK <--
                    // SY <--
                )
            },
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        ) { contentPadding ->
            when {
                state.isLoading -> {
                    LoadingScreen(Modifier.padding(contentPadding))
                }
                state.searchQuery.isNullOrEmpty() && !state.hasActiveFilters && state.isLibraryEmpty -> {
                    val handler = LocalUriHandler.current
                    EmptyScreen(
                        stringRes = MR.strings.information_empty_library,
                        modifier = Modifier.padding(contentPadding),
                        actions = persistentListOf(
                            EmptyScreenAction(
                                stringRes = MR.strings.getting_started_guide,
                                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                                onClick = { handler.openUri(GETTING_STARTED_URL) },
                            ),
                        ),
                    )
                }
                else -> {
                    LibraryContent(
                        categories = state.displayedCategories,
                        // KMK -->
                        activeCategoryIndex = state.coercedActiveCategoryIndex,
                        // KMK <--
                        searchQuery = state.searchQuery,
                        selection = state.selection,
                        contentPadding = contentPadding,
                        currentPage = state.coercedActiveCategoryIndex,
                        hasActiveFilters = state.hasActiveFilters,
                        showPageTabs = state.showCategoryTabs || !state.searchQuery.isNullOrEmpty(),
                        onChangeCurrentPage = screenModel::updateActiveCategoryIndex,
                        onClickManga = { navigator.push(MangaScreen(it)) },
                        onContinueReadingClicked = { it: LibraryManga ->
                            scope.launchIO {
                                val chapter = screenModel.getNextUnreadChapter(it.manga)
                                if (chapter != null) {
                                    context.startActivity(
                                        ReaderActivity.newIntent(context, chapter.mangaId, chapter.id),
                                    )
                                } else {
                                    val activeBridge = eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.getLinkForPrimary(it.manga.id)
                                    val openedBridge = if (activeBridge != null) {
                                        TakimiV21Coordinator.openNextChapterViaBridgeLink(context, activeBridge)
                                    } else {
                                        false
                                    }
                                    if (!openedBridge) {
                                        snackbarHostState.showSnackbar(context.stringResource(MR.strings.no_next_chapter))
                                    }
                                }
                            }
                            Unit
                        }.takeIf { state.showMangaContinueButton },
                        onToggleSelection = screenModel::toggleSelection,
                        onToggleRangeSelection = { category, manga ->
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            screenModel.toggleRangeSelection(category, manga)
                        },
                        onRefresh = {
                            // Shelf-specific refresh and Radar remain available through the toolbar.
                            refreshLibrary(null)
                        },
                        onGlobalSearchClicked = {
                            navigator.push(GlobalSearchScreen(screenModel.state.value.searchQuery ?: ""))
                        },
                        getItemCountForCategory = { state.getItemCountForCategory(it) },
                        getDisplayMode = { screenModel.getDisplayMode() },
                        getColumnsForOrientation = { screenModel.getColumnsForOrientation(it) },
                        getItemsForCategory = { state.getItemsForCategory(it) },
                    )
                }
            }
        }

        val onDismissRequest = screenModel::closeDialog
        when (val dialog = state.dialog) {
            is LibraryScreenModel.Dialog.SettingsSheet -> run {
                LibrarySettingsDialog(
                    onDismissRequest = onDismissRequest,
                    screenModel = settingsScreenModel,
                    category = state.activeCategory?.takeUnless { isVirtualLibraryCategory(it.id) },
                    // SY -->
                    hasCategories = state.libraryData.categories.fastAny { !it.isSystemCategory },
                    // SY <--
                    // KMK -->
                    categories = state.libraryData.categories.filterNot(Category::isSystemCategory),
                    // KMK <--
                )
            }
            is LibraryScreenModel.Dialog.ChangeCategory -> {
                ChangeCategoryDialog(
                    initialSelection = dialog.initialSelection,
                    onDismissRequest = onDismissRequest,
                    onEditCategories = {
                        // KMK -->
                        // screenModel.clearSelection()
                        // KMK <--
                        navigator.push(CategoryScreen())
                    },
                    onConfirm = { include, exclude ->
                        screenModel.clearSelection()
                        screenModel.setMangaCategories(dialog.manga, include, exclude)
                    },
                )
            }
            is LibraryScreenModel.Dialog.DeleteManga -> {
                DeleteLibraryMangaDialog(
                    containsLocalManga = dialog.manga.any(Manga::isLocal),
                    onDismissRequest = onDismissRequest,
                    onConfirm = { deleteManga, deleteChapter ->
                        screenModel.removeMangas(dialog.manga, deleteManga, deleteChapter)
                        screenModel.clearSelection()
                    },
                )
            }
            // KMK -->
            is LibraryScreenModel.Dialog.ResetInfoManga -> {
                ResetInfoMangaDialog(
                    onDismissRequest = onDismissRequest,
                    onConfirm = { screenModel.resetInfo(dialog.manga.map(Manga::id)) },
                )
            }
            // KMK <--
            // SY -->
            LibraryScreenModel.Dialog.SyncFavoritesWarning -> {
                SyncFavoritesWarningDialog(
                    onDismissRequest = onDismissRequest,
                    onAccept = {
                        onDismissRequest()
                        screenModel.onAcceptSyncWarning()
                    },
                )
            }
            LibraryScreenModel.Dialog.SyncFavoritesConfirm -> {
                SyncFavoritesConfirmDialog(
                    onDismissRequest = onDismissRequest,
                    onAccept = {
                        onDismissRequest()
                        screenModel.runSync()
                    },
                )
            }
            is LibraryScreenModel.Dialog.RecommendationSearchSheet -> {
                RecommendationSearchBottomSheetDialog(
                    onDismissRequest = onDismissRequest,
                    onSearchRequest = {
                        onDismissRequest()
                        screenModel.clearSelection()
                        screenModel.runRecommendationSearch(dialog.manga)
                    },
                )
            }
            // SY <--
            // TakimiSU -->
            is LibraryScreenModel.Dialog.SmartShelvesSheet -> {
                SmartShelvesDialog(
                    initialEnabled = screenModel.getSmartShelvesEnabled(),
                    initialShelves = screenModel.getSmartShelves(),
                    onDismissRequest = onDismissRequest,
                    onSave = { enabled, shelves ->
                        screenModel.saveSmartShelves(enabled, shelves)
                        onDismissRequest()
                    },
                )
            }
            // TakimiSU <--
            null -> {}
        }

        // SY -->
        SyncFavoritesProgressDialog(
            status = screenModel.favoritesSync.status.collectAsState().value,
            setStatusIdle = { screenModel.favoritesSync.status.value = FavoritesSyncStatus.Idle },
            openManga = { navigator.push(MangaScreen(it)) },
        )

        RecommendationSearchProgressDialog(
            status = screenModel.recommendationSearch.status.collectAsState().value,
            setStatusIdle = { screenModel.recommendationSearch.status.value = SearchStatus.Idle },
            setStatusCancelling = { screenModel.recommendationSearch.status.value = SearchStatus.Cancelling },
        )
        // SY <--

        if (showMarathonDialog) {
            TakimiMarathonDialog(
                onDismissRequest = { showMarathonDialog = false },
            )
        }

        BackHandler(enabled = state.selectionMode || state.searchQuery != null) {
            when {
                state.selectionMode -> screenModel.clearSelection()
                state.searchQuery != null -> screenModel.search(null)
            }
        }

        LaunchedEffect(state.selectionMode, state.dialog) {
            HomeScreen.showBottomNav(!state.selectionMode)
        }

        LaunchedEffect(state.isLoading) {
            if (!state.isLoading) {
                (context as? MainActivity)?.ready = true

                // AM (DISCORD) -->
                with(DiscordRPCService) {
                    discordScope.launchIO { setScreen(context, DiscordScreen.LIBRARY) }
                }
                // <-- AM (DISCORD)
            }
        }

        // SY -->
        val recSearchState by screenModel.recommendationSearch.status.collectAsState()
        LaunchedEffect(recSearchState) {
            when (val current = recSearchState) {
                is SearchStatus.Finished.WithResults -> {
                    RecommendsScreen.Args.MergedSourceMangas(current.results)
                        .let(::RecommendsScreen)
                        .let(navigator::push)

                    screenModel.recommendationSearch.status.value = SearchStatus.Idle
                }
                is SearchStatus.Finished.WithoutResults -> {
                    context.toast(SYMR.strings.rec_no_results)
                    screenModel.recommendationSearch.status.value = SearchStatus.Idle
                }
                is SearchStatus.Cancelling -> {
                    screenModel.cancelRecommendationSearch()
                    screenModel.recommendationSearch.status.value = SearchStatus.Idle
                }
                else -> {}
            }
        }
        // SY <--

        LaunchedEffect(Unit) {
            launch { queryEvent.receiveAsFlow().collect(screenModel::search) }
            launch { requestSettingsSheetEvent.receiveAsFlow().collectLatest { screenModel.showSettingsDialog() } }
            launch { requestSmartShelvesEvent.receiveAsFlow().collectLatest { screenModel.showSmartShelvesDialog() } }
        }
    }

    // For invoking search from other screen
    private val queryEvent = Channel<String>()
    suspend fun search(query: String) = queryEvent.send(query)

    // For opening settings sheet in LibraryController
    private val requestSettingsSheetEvent = Channel<Unit>()
    private suspend fun requestOpenSettingsSheet() = requestSettingsSheetEvent.send(Unit)

    // TakimiSU -->
    private val requestSmartShelvesEvent = Channel<Unit>(Channel.CONFLATED)
    fun requestOpenSmartShelves() {
        requestSmartShelvesEvent.trySend(Unit)
    }
    // TakimiSU <--
}
