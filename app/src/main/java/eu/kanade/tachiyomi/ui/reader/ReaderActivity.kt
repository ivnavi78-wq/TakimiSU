package eu.kanade.tachiyomi.ui.reader

import android.annotation.SuppressLint
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.LAYER_TYPE_HARDWARE
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.graphics.Insets
import androidx.core.net.toUri
import androidx.core.transition.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.google.android.material.transition.platform.MaterialContainerTransform
import com.hippo.unifile.UniFile
import eu.kanade.core.util.ifSourcesLoaded
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.reader.ChapterListDialog
import eu.kanade.presentation.reader.DisplayRefreshHost
import eu.kanade.presentation.reader.OrientationSelectDialog
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import eu.kanade.presentation.reader.ReadingModeSelectDialog
import eu.kanade.presentation.reader.appbars.NavBarType
import eu.kanade.presentation.reader.appbars.ReaderAppBars
import eu.kanade.presentation.reader.settings.ReaderSettingsDialog
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.connections.discord.DiscordRPCService
import eu.kanade.tachiyomi.data.connections.discord.ReaderData
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.databinding.ReaderActivityBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.setting.StripSample
import eu.kanade.tachiyomi.ui.reader.setting.StripShape
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerConfig
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.VerticalPagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.isNightMode
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.source.isEhBasedSource
import kotlinx.collections.immutable.persistentSetOf
import kotlinx.collections.immutable.toImmutableList
import kotlinx.collections.immutable.toImmutableSet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.Constants
import tachiyomi.core.common.i18n.pluralStringResource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.UrlUtils
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.ByteArrayOutputStream
import kotlin.time.Duration.Companion.milliseconds
import androidx.compose.ui.graphics.Color as ComposeColor

class ReaderActivity : BaseActivity() {

    companion object {

        fun newIntent(context: Context, mangaId: Long?, chapterId: Long?/* SY --> */, page: Int? = null/* SY <-- */): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                // SY -->
                putExtra("page", page)
                // SY <--
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    private val readerPreferences = Injekt.get<ReaderPreferences>()
    private val preferences = Injekt.get<BasePreferences>()

    // KMK -->
    val themeCoverBased = Injekt.get<UiPreferences>().themeCoverBased().get()
    // KMK <--

    // AM (CONNECTIONS) -->
    private val connectionsPreferences: ConnectionsPreferences = Injekt.get()
    // <-- AM (CONNECTIONS)

    lateinit var binding: ReaderActivityBinding

    val viewModel by viewModels<ReaderViewModel>()
    private var assistUrl: String? = null

    // SY -->
    private val sourceManager = Injekt.get<SourceManager>()
    // SY <--

    /**
     * Configuration at reader level, like background color or forced orientation.
     */
    private var config: ReaderConfig? = null

    private var menuToggleToast: Toast? = null
    private var readingModeToast: Toast? = null
    private val displayRefreshHost = DisplayRefreshHost()

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var loadingIndicator: ReaderProgressIndicator? = null

    var isScrollingThroughPages = false
        private set

    private var takimiRelaunching = false

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val newManga = intent.extras?.getLong("manga", -1L) ?: -1L
        val newChapter = intent.extras?.getLong("chapter", -1L) ?: -1L
        val newPage = intent.extras?.getInt("page", -1)?.takeUnless { it == -1 }
        if (newManga <= 0L || newChapter <= 0L || takimiRelaunching) return
        takimiRelaunching = true
        // KMK -->
        viewModel.clearInitialFailure()
        // KMK <--
        if (!TakimiReaderSession.shouldPreserveSessionOnDispose()) {
            TakimiReaderSession.markRelaunchPreserveSession(resumeAutoScroll = false)
        }
        val appCtx = applicationContext
        val relaunch = newIntent(appCtx, newManga, newChapter, newPage).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        finish()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
            { runCatching { appCtx.startActivity(relaunch) } },
            80L,
        )
    }

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    private var firstImageTiming: eu.kanade.tachiyomi.data.library.TakimiTimings.Token? = null

    private var selectedImagePage: ReaderPage? = null
    private var selectedImageTiming: eu.kanade.tachiyomi.data.library.TakimiTimings.Token? = null

    private fun clearSelectedImageTiming() {
        eu.kanade.tachiyomi.data.library.TakimiTimings.finish(selectedImageTiming, "superseded_or_no_callback")
        selectedImageTiming = null
        selectedImagePage = null
    }

    internal fun onDiagnosticSelectedImageReady(page: ReaderPage) {
        if (selectedImagePage !== page) return
        val timing = selectedImageTiming ?: return
        selectedImageTiming = null
        eu.kanade.tachiyomi.data.library.TakimiTimings.finish(timing)
    }

    internal fun onDiagnosticImageDecoded() {
        val timing = firstImageTiming ?: return
        firstImageTiming = null
        eu.kanade.tachiyomi.data.library.TakimiTimings.finish(timing)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        firstImageTiming = eu.kanade.tachiyomi.data.library.TakimiTimings.begin(
            eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.READER_FIRST_IMAGE,
        )
        registerSecureActivity(this)
        overrideActivityTransition(
            OVERRIDE_TRANSITION_OPEN,
            R.anim.shared_axis_x_push_enter,
            R.anim.shared_axis_x_push_exit,
        )

        enableEdgeToEdge()
        window.isNavigationBarContrastEnforced = false
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        binding = ReaderActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.setComposeOverlay()

        if (viewModel.needsInit()) {
            val manga = intent.extras?.getLong("manga", -1) ?: -1L
            val chapter = intent.extras?.getLong("chapter", -1) ?: -1L
            // SY -->
            val page = intent.extras?.getInt("page", -1).takeUnless { it == -1 }
            // SY <--
            if (manga == -1L || chapter == -1L) {
                finish()
                return
            }
            NotificationReceiver.dismissNotification(this, manga.hashCode(), Notifications.ID_NEW_CHAPTERS)

            // KMK -->
            viewModel.openInitialChapter(manga, chapter, page)
            // KMK <--
        }

        config = ReaderConfig()
        setMenuVisibility(viewModel.state.value.menuVisible)

        // EXH -->
        enableExhAutoScroll()
        // EXH <--

        // Finish when incognito mode is disabled
        preferences.incognitoMode().changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.manga }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { updateViewer() }
            .launchIn(lifecycleScope)

        // KMK --> Re-evaluate an inherited mode immediately without replacing per-title flags.
        readerPreferences.useAutoWebtoon().changes()
            .distinctUntilChanged()
            .drop(1)
            .onEach { refreshInheritedMode() }
            .launchIn(lifecycleScope)
        // KMK <--

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        TakimiScanEnhancer.reloadTrigger
            .drop(1)
            .onEach {
                val currentViewer = viewModel.state.value.viewer
                if (currentViewer is eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer) {
                    currentViewer.forceReloadPages()
                } else {
                    viewModel.state.value.viewerChapters?.let(::setChapters)
                }
                android.widget.Toast.makeText(
                    this@ReaderActivity,
                    "Обработка применена к главе",
                    android.widget.Toast.LENGTH_SHORT,
                ).show()
            }
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page /* SY --> */, event.secondPage /* SY <-- */)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    private fun ReaderActivityBinding.setComposeOverlay(): Unit = composeOverlay.setComposeContent {
        // KMK -->
        TachiyomiTheme(
            seedColor = seedColorState().takeIf { themeCoverBased },
            typography = MaterialTheme.typography.copy(
                bodyLarge = MaterialTheme.typography.bodySmall,
            ),
        ) {
            val context = LocalContext.current
            // KMK <--
            val state by viewModel.state.collectAsState()
            val showPageNumber by readerPreferences.showPageNumber().collectAsState()
            val settingsScope = rememberCoroutineScope()
            val settingsScreenModel = remember(settingsScope) {
                ReaderSettingsScreenModel(
                    readerState = viewModel.state,
                    scope = settingsScope,
                    onChangeReadingMode = viewModel::setMangaReadingMode,
                    onChangeOrientation = viewModel::setMangaOrientationType,
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                // KMK --> Keep filter and brightness controls independent of the page counter.
                ContentOverlay(brightness = state.brightnessOverlayValue)
                // KMK <--

                // TakimiSU -->
                TakimiReaderOverlay(
                    mangaId = viewModel.manga?.id ?: -1L,
                    window = window,
                    viewer = state.viewer,
                    // KMK -->
                    menuVisible = state.menuVisible || state.dialog != null || state.isLoadingAdjacentChapter,
                    // KMK <--
                    showPageNumber = showPageNumber,
                    // KMK -->
                    currentPageText = state.currentPageText,
                    // KMK <--
                    totalPages = state.totalPages,
                    currentChapterId = state.viewerChapters?.currChapter?.chapter?.id,
                    currentChapterName = state.viewerChapters?.currChapter?.chapter?.name.orEmpty(),
                    currentChapterNumber = state.viewerChapters?.currChapter?.chapter?.chapter_number?.toDouble() ?: -1.0,
                    currentPageIndex = (state.currentPage - 1).coerceAtLeast(0),
                    onJumpToPageIndex = { moveToPageIndex(it) },
                    // KMK -->
                    onTimerExpired = {
                        viewModel.toggleAutoScroll(false)
                        setMenuVisibility(true)
                    },
                    changingConfiguration = { isChangingConfigurations },
                    // KMK <--
                    onExitReader = { finish() },
                    onOpenSettings = viewModel::openSettingsDialog,
                )
                // TakimiSU <--

                AppBars(state = state)
                // KMK --> A separate dialog window can take the next chapter key after loading has ended.
                if (state.isLoadingAdjacentChapter) {
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.32f),
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Row(
                                    modifier = Modifier.padding(24.dp),
                                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CircularProgressIndicator()
                                    Text(stringResource(MR.strings.loading))
                                }
                            }
                        }
                    }
                }
                // KMK <--
            }

            // TakimiSU v2.6a --> Broken chapter intercept right inside Reader
            // KMK -->
            val initialErr by viewModel.initialFailure.collectAsState()
            initialErr?.let { failure ->
                val (err, errMangaId, errChapterId, requestedPage) = failure
                LaunchedEffect(failure) {
                    loadingIndicator?.let { binding.readerContainer.removeView(it) }
                }
                // KMK <--
                val repairScope = rememberCoroutineScope()
                var repairing by remember(errMangaId, errChapterId) { mutableStateOf(false) }
                val cooldown = remember(err) { err.readerCooldown() }
                // KMK -->
                var remainingMs by remember(err) { mutableLongStateOf(cooldown?.readerCooldownRemainingMillis() ?: 0L) }
                // KMK <--
                // KMK -->
                LaunchedEffect(cooldown) {
                    if (cooldown == null) return@LaunchedEffect
                    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                        while (true) {
                            remainingMs = cooldown.readerCooldownRemainingMillis()
                            if (remainingMs == 0L) break
                            delay(minOf(remainingMs, 1000L))
                        }
                    }
                }
                // KMK <--
                AlertDialog(
                    onDismissRequest = { if (!repairing) finish() },
                    title = { Text(if (cooldown != null) stringResource(KMR.strings.takimi_reader_paused) else stringResource(KMR.strings.takimi_reader_load_error)) },
                    text = {
                        Text(
                            if (cooldown != null) {
                                if (remainingMs > 0L) {
                                    val seconds = remainingMs / 1000L + if (remainingMs % 1000L != 0L) 1L else 0L
                                    stringResource(KMR.strings.takimi_reader_cooldown, seconds)
                                } else {
                                    stringResource(KMR.strings.takimi_reader_resume)
                                }
                            } else if (repairing) {
                                "Радар ищет рабочую замену на других источниках..."
                            } else {
                                err.message?.take(220) ?: "Источник вернул ошибку или пустой список страниц"
                            },
                        )
                    },
                    confirmButton = {
                        if (cooldown == null) {
                            Button(
                                enabled = !repairing,
                                onClick = {
                                    repairing = true
                                    repairScope.launch {
                                        try {
                                            val ok = eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
                                                .interceptAndOpenChapterOnAlternativeSource(
                                                    context = this@ReaderActivity,
                                                    mangaId = errMangaId,
                                                    chapterId = errChapterId,
                                                )
                                            if (!isFinishing && !isDestroyed &&
                                                viewModel.initialFailure.value === failure
                                            ) {
                                                if (ok) {
                                                    viewModel.clearInitialFailure()
                                                } else {
                                                    toast("Рабочая замена на других источниках не найдена")
                                                }
                                            }
                                        } catch (e: kotlinx.coroutines.CancellationException) {
                                            throw e
                                        } catch (e: Exception) {
                                            if (!isFinishing && !isDestroyed &&
                                                viewModel.initialFailure.value === failure
                                            ) {
                                                toast("Не удалось выполнить поиск замены")
                                            }
                                        } finally {
                                            repairing = false
                                        }
                                    }
                                },
                            ) {
                                Text(if (repairing) "Ищу..." else "Найти замену")
                            }
                        }
                    },
                    dismissButton = {
                        Row {
                            TextButton(
                                enabled = !repairing && remainingMs == 0L,
                                onClick = {
                                    viewModel.clearInitialFailure()
                                    // KMK --> Keep a bookmark or explicit page across retries.
                                    val retryIntent = newIntent(this@ReaderActivity, errMangaId, errChapterId, requestedPage)
                                    // KMK <--
                                    startActivity(retryIntent)
                                },
                            ) {
                                Text(stringResource(MR.strings.action_retry))
                            }
                            TextButton(
                                enabled = !repairing,
                                onClick = { finish() },
                            ) {
                                Text("Закрыть")
                            }
                        }
                    },
                )
            }
            // TakimiSU v2.6a <--

            val onDismissRequest = viewModel::closeDialog
            when (state.dialog) {
                is ReaderViewModel.Dialog.Settings -> {
                    // KMK --> Keep settings on the app palette while the reading overlay follows the cover.
                    TachiyomiTheme {
                        ReaderSettingsDialog(
                            onDismissRequest = onDismissRequest,
                            onShowMenus = { setMenuVisibility(true) },
                            onHideMenus = { setMenuVisibility(false) },
                            screenModel = settingsScreenModel,
                        )
                    }
                    // KMK <--
                }

                is ReaderViewModel.Dialog.ReadingModeSelect -> {
                    ReadingModeSelectDialog(
                        onDismissRequest = onDismissRequest,
                        screenModel = settingsScreenModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            if (!readerPreferences.showReadingMode().get()) {
                                menuToggleToast = toast(stringRes)
                            }
                        },
                    )
                }

                is ReaderViewModel.Dialog.OrientationModeSelect -> {
                    OrientationSelectDialog(
                        onDismissRequest = onDismissRequest,
                        screenModel = settingsScreenModel,
                        onChange = { stringRes ->
                            menuToggleToast?.cancel()
                            menuToggleToast = toast(stringRes)
                        },
                    )
                }

                is ReaderViewModel.Dialog.PageActions -> {
                    ReaderPageActionsDialog(
                        onDismissRequest = onDismissRequest,
                        onSetAsCover = viewModel::setAsCover,
                        onShare = viewModel::shareImage,
                        // SY -->
                        onSave = { extra -> viewModel.saveImage(extra) },
                        onShareCombined = viewModel::shareImages,
                        onSaveCombined = { viewModel.saveImages() },
                        hasExtraPage = (state.dialog as? ReaderViewModel.Dialog.PageActions)?.extraPage != null,
                    )
                }

                is ReaderViewModel.Dialog.ChapterList -> {
                    var chapters by remember {
                        mutableStateOf(viewModel.getChapters().toImmutableList())
                    }
                    ChapterListDialog(
                        onDismissRequest = onDismissRequest,
                        screenModel = settingsScreenModel,
                        chapters = chapters,
                        onClickChapter = {
                            viewModel.loadNewChapterFromDialog(it)
                            onDismissRequest()
                        },
                        onBookmark = { chapter ->
                            viewModel.toggleBookmark(chapter.id, !chapter.bookmark)
                            chapters = chapters.map {
                                if (it.chapter.id == chapter.id) {
                                    it.copy(chapter = chapter.copy(bookmark = !chapter.bookmark))
                                } else {
                                    it
                                }
                            }.toImmutableList()
                        },
                        state.dateRelativeTime,
                        // KMK -->
                        onDownloadAction = { chapter, action ->
                            viewModel.handleDownloadAction(chapter, action)
                        },
                        // KMK <--
                    )
                }

                ReaderViewModel.Dialog.AutoScrollHelp -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    confirmButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                    title = { Text(text = stringResource(SYMR.strings.eh_autoscroll_help)) },
                    text = { Text(text = stringResource(SYMR.strings.eh_autoscroll_help_message)) },
                )

                ReaderViewModel.Dialog.BoostPageHelp -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    confirmButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                    title = { Text(text = stringResource(SYMR.strings.eh_boost_page_help)) },
                    text = { Text(text = stringResource(SYMR.strings.eh_boost_page_help_message)) },
                )

                ReaderViewModel.Dialog.RetryAllHelp -> AlertDialog(
                    onDismissRequest = onDismissRequest,
                    confirmButton = {
                        TextButton(onClick = onDismissRequest) {
                            Text(text = stringResource(MR.strings.action_ok))
                        }
                    },
                    title = { Text(text = stringResource(SYMR.strings.eh_retry_all_help)) },
                    text = { Text(text = stringResource(SYMR.strings.eh_retry_all_help_message)) },
                )
                // SY <--
                null -> {}
            }
        }
    }

    /**
     * Called when the activity is destroyed. Cleans up the viewer, configuration and any view.
     */
    override fun onDestroy() {
        clearSelectedImageTiming()
        firstImageTiming = null
        super.onDestroy()
        viewModel.state.value.viewer?.destroy()
        config = null
        menuToggleToast?.cancel()
        readingModeToast?.cancel()
    }

    override fun onPause() {
        clearSelectedImageTiming()
        firstImageTiming = null
        TakimiReaderSession.resetInput()
        val session = viewModel.pauseReadTimer()
        if (session != null) {
            lifecycleScope.launchNonCancellable {
                viewModel.saveReadSession(session)
            }
        }

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = true)
        // <-- AM (DISCORD)

        super.onPause()
    }

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        // KMK -->
        applyPreferredHighRefreshRate()
        // KMK <--
        TakimiReaderSession.updateDeadline(android.os.SystemClock.elapsedRealtime())
        if (TakimiReaderSession.timer.value == ReaderTimer.Expired) viewModel.toggleAutoScroll(false)
        viewModel.restartReadTimer()

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = false)
        // <-- AM (DISCORD)

        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        viewModel.onActivityFinish()
        super.finish()
        overrideActivityTransition(
            OVERRIDE_TRANSITION_CLOSE,
            R.anim.shared_axis_x_pop_enter,
            R.anim.shared_axis_x_pop_exit,
        )
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_N) {
            loadNextChapter()
            return true
        } else if (keyCode == KeyEvent.KEYCODE_P) {
            loadPreviousChapter()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    // KMK -->
    private fun applyPreferredHighRefreshRate() {
        val store = Injekt.get<tachiyomi.core.common.preference.PreferenceStore>()
        val enabled = store.getBoolean(TakimiReaderSession.FORCE_HIGH_HZ_PREF_KEY, true).get()
        val screen = display ?: return
        val attrs = window.attributes
        // On ARR displays request a render rate without locking the panel to a physical mode.
        val fixedMode = if (enabled && !screen.hasArrSupport()) {
            val current = screen.mode
            screen.supportedModes.filter {
                it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight
            }.maxByOrNull { it.refreshRate }
        } else {
            null
        }
        val mode = fixedMode?.modeId ?: 0
        val rate = when {
            !enabled -> 0f
            fixedMode != null -> fixedMode.refreshRate
            else -> screen.supportedRefreshRates.maxOrNull()
                ?: screen.getSuggestedFrameRate(android.view.Display.FRAME_RATE_CATEGORY_HIGH)
        }
        if (attrs.preferredDisplayModeId != mode || attrs.preferredRefreshRate != rate) {
            attrs.preferredDisplayModeId = mode
            attrs.preferredRefreshRate = rate
            window.attributes = attrs
        }
    }
    // KMK <--

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // KMK --> Keep the reader window focused while the previous touch and navigation controls are suspended.
        if (viewModel.state.value.isLoadingAdjacentChapter) return super.dispatchKeyEvent(event)
        // KMK <--
        if (viewModel.state.value.viewer != null && !viewModel.state.value.menuVisible &&
            viewModel.state.value.dialog == null && TakimiReaderSession.handleVolumeKeyForAutoScroll(event)
        ) {
            return true
        }
        val handled = viewModel.state.value.viewer?.handleKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    /**
     * Dispatches a generic motion event. If the viewer doesn't handle it, call the default
     * implementation.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = viewModel.state.value.viewer?.handleGenericMotionEvent(event) ?: false
        return handled || super.dispatchGenericMotionEvent(event)
    }

    @Composable
    // KMK -->
    private fun ContentOverlay(brightness: Int) {
        // KMK <--
        val flashOnPageChange by readerPreferences.flashOnPageChange().collectAsState()

        val colorOverlayEnabled by readerPreferences.colorFilter().collectAsState()
        val colorOverlay by readerPreferences.colorFilterValue().collectAsState()
        val colorOverlayMode by readerPreferences.colorFilterMode().collectAsState()
        val colorOverlayBlendMode = remember(colorOverlayMode) {
            ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
        }

        ReaderContentOverlay(
            // KMK -->
            brightness = brightness,
            // KMK <--
            color = colorOverlay.takeIf { colorOverlayEnabled },
            colorBlendMode = colorOverlayBlendMode,
        )

        if (flashOnPageChange) {
            DisplayRefreshHost(hostState = displayRefreshHost)
        }
    }

    @Composable
    fun AppBars(state: ReaderViewModel.State) {
        if (!ifSourcesLoaded()) {
            return
        }

        val isHttpSource = viewModel.getSource() is HttpSource

        val cropBorderPaged by readerPreferences.cropBorders().collectAsState()
        val cropBorderWebtoon by readerPreferences.cropBordersWebtoon().collectAsState()
        // SY -->
        // KMK -->
        val readingMode = state.modeChoice.mode.flagValue
        // KMK <--
        val isPagerType = ReadingMode.isPagerType(readingMode)
        val isWebtoon = ReadingMode.WEBTOON.flagValue == readingMode
        val cropBorderContinuousVertical by readerPreferences.cropBordersContinuousVertical().collectAsState()
        val cropEnabled = if (isPagerType) {
            cropBorderPaged
        } else if (isWebtoon) {
            cropBorderWebtoon
        } else {
            cropBorderContinuousVertical
        }
        val bottomButtonChanges = remember {
            readerPreferences.readerBottomButtons().changes().map { it.toImmutableSet() }
        }
        val readerBottomButtons by bottomButtonChanges.collectAsState(persistentSetOf())
        val dualPageSplitPaged by readerPreferences.dualPageSplitPaged().collectAsState()

        val forceHorizontalSeekbar by readerPreferences.forceHorizontalSeekbar().collectAsState()
        val landscapeVerticalSeekbar by readerPreferences.landscapeVerticalSeekbar().collectAsState()
        val leftHandedVerticalSeekbar by readerPreferences.leftVerticalSeekbar().collectAsState()
        val configuration = LocalConfiguration.current
        val verticalSeekbarLandscape =
            configuration.orientation == Configuration.ORIENTATION_LANDSCAPE && landscapeVerticalSeekbar
        val verticalSeekbarHorizontal = configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        val viewerIsVertical = (state.viewer is WebtoonViewer || state.viewer is VerticalPagerViewer)
        val showVerticalSeekbar =
            !forceHorizontalSeekbar && (verticalSeekbarLandscape || verticalSeekbarHorizontal) && viewerIsVertical
        val navBarType = when {
            !showVerticalSeekbar -> NavBarType.Bottom
            leftHandedVerticalSeekbar -> NavBarType.VerticalLeft
            else -> NavBarType.VerticalRight
        }
        // SY <--

        ReaderAppBars(
            visible = state.menuVisible,

            mangaTitle = state.manga?.title,
            chapterTitle = state.currentChapter?.chapter?.name,
            navigateUp = onBackPressedDispatcher::onBackPressed,
            onClickTopAppBar = ::openMangaScreen,
            bookmarked = state.bookmarked,
            onToggleBookmarked = viewModel::toggleChapterBookmark,
            onOpenInWebView = ::openChapterInWebView.takeIf { isHttpSource },
            onOpenInBrowser = ::openChapterInBrowser.takeIf { isHttpSource },
            onShare = ::shareChapter.takeIf { isHttpSource },

            viewer = state.viewer,
            onNextChapter = ::loadNextChapter,
            enabledNext = state.viewerChapters?.nextChapter != null,
            onPreviousChapter = ::loadPreviousChapter,
            enabledPrevious = state.viewerChapters?.prevChapter != null,
            currentPage = state.currentPage,
            totalPages = state.totalPages,
            onPageIndexChange = {
                isScrollingThroughPages = true
                moveToPageIndex(it)
            },

            readingMode = ReadingMode.fromPreference(
                state.manga?.readingMode?.toInt(),
            ),
            onClickReadingMode = viewModel::openReadingModeSelectDialog,
            orientation = ReaderOrientation.fromPreference(
                viewModel.getMangaOrientation(resolveDefault = false),
            ),
            onClickOrientation = viewModel::openOrientationModeSelectDialog,
            cropEnabled = cropEnabled,
            onClickCropBorder = {
                // KMK -->
                val enabled = viewModel.toggleCropBorders()
                menuToggleToast?.cancel()
                menuToggleToast = toast(
                    when {
                        !enabled -> KMR.strings.takimi_crop_off
                        isWebtoon -> KMR.strings.takimi_strip_crop_on
                        else -> KMR.strings.takimi_crop_on
                    },
                )
                // KMK <--
            },
            onClickSettings = viewModel::openSettingsDialog,
            // SY -->
            isExhToolsVisible = state.ehUtilsVisible,
            onSetExhUtilsVisibility = viewModel::showEhUtils,
            isAutoScroll = state.autoScroll,
            isAutoScrollEnabled = state.isAutoScrollEnabled,
            onToggleAutoscroll = viewModel::toggleAutoScroll,
            autoScrollFrequency = state.ehAutoscrollFreq,
            onSetAutoScrollFrequency = viewModel::setAutoScrollFrequency,
            onClickAutoScrollHelp = viewModel::openAutoScrollHelpDialog,
            onClickRetryAll = ::exhRetryAll,
            onClickRetryAllHelp = viewModel::openRetryAllHelp,
            onClickBoostPage = ::exhBoostPage,
            onClickBoostPageHelp = viewModel::openBoostPageHelp,
            currentPageText = state.currentPageText,
            navBarType = navBarType,
            enabledButtons = readerBottomButtons,
            // KMK -->
            currentReadingMode = state.modeChoice.mode,
            // KMK <--
            dualPageSplitEnabled = dualPageSplitPaged,
            doublePages = state.doublePages,
            onClickChapterList = viewModel::openChapterListDialog,
            onClickPageLayout = {
                if (readerPreferences.pageLayout().get() == PagerConfig.PageLayout.AUTOMATIC) {
                    (viewModel.state.value.viewer as? PagerViewer)?.config?.let { config ->
                        config.doublePages = !config.doublePages
                        reloadChapters(config.doublePages, true)
                    }
                } else {
                    readerPreferences.pageLayout().set(1 - readerPreferences.pageLayout().get())
                }
            },
            onClickShiftPage = ::shiftDoublePages,
            // SY <--
        )
    }

    // KMK -->
    @Composable
    private fun seedColorState(): ComposeColor? {
        val state by viewModel.state.collectAsState()
        return state.manga?.asMangaCover()?.vibrantCoverColor?.let { ComposeColor(it) }
            ?: seedColorStatic()
    }

    private fun seedColorStatic(): ComposeColor? {
        return viewModel.manga?.asMangaCover()?.vibrantCoverColor?.let { ComposeColor(it) }
            ?: intent.extras?.getLong("manga")?.takeIf { it > 0 }
                ?.let { MangaCover.vibrantCoverColorMap[it] }
                ?.let { ComposeColor(it) }
    }
    // KMK <--

    // EXH -->
    // KMK -->
    private fun enableExhAutoScroll() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                combine(
                    readerPreferences.autoscrollInterval().changes(),
                    viewModel.state.map { state ->
                        // KMK -->
                        state.viewer.takeIf { state.autoScroll && !state.menuVisible && state.dialog == null && !state.isLoadingAdjacentChapter }
                        // KMK <--
                    }.distinctUntilChanged(),
                    TakimiReaderSession.autoScrollActive,
                ) { seconds, viewer, continuous ->
                    if (continuous || viewer == null) null else intervalMillis(seconds)?.let { viewer to it }
                }.distinctUntilChanged().collectLatest { request ->
                    if (request == null) return@collectLatest
                    val (viewer, interval) = request
                    var linear = false
                    try {
                        while (true) {
                            when (viewer) {
                                is PagerViewer -> viewer.moveToNext()
                                is WebtoonViewer -> {
                                    linear = readerPreferences.smoothAutoScroll().get()
                                    if (linear) viewer.linearScroll(interval.milliseconds) else viewer.scrollDown()
                                }
                            }
                            delay(interval)
                        }
                    } finally {
                        if (linear && viewer is WebtoonViewer) viewer.recycler.stopScroll()
                    }
                }
            }
        }
        TakimiReaderSession.autoScrollActive
            .onEach { if (it && viewModel.state.value.autoScroll) viewModel.toggleAutoScroll(false) }
            .launchIn(lifecycleScope)
    }

    internal fun onBookEnd() {
        viewModel.toggleAutoScroll(false)
        TakimiReaderSession.onBookEnd()
        showMenu()
    }
    // KMK <--

    private fun exhRetryAll() {
        var retried = 0

        viewModel.state.value.viewerChapters
            ?.currChapter
            ?.pages
            ?.forEachIndexed { _, page ->
                var shouldQueuePage = false
                if (page.status is Page.State.Error) {
                    shouldQueuePage = true
                } /*else if (page.status == Page.State.LoadPage ||
                                    page.status == Page.State.DownloadImage) {
                                // Do nothing
                            }*/

                if (shouldQueuePage) {
                    page.status = Page.State.Queue
                } else {
                    return@forEachIndexed
                }

                // If we are using EHentai/ExHentai, get a new image URL
                viewModel.manga?.let { m ->
                    val src = sourceManager.get(m.source)
                    if (src?.isEhBasedSource() == true) {
                        page.imageUrl = null
                    }
                }

                val loader = page.chapter.pageLoader
                if (page.index == exhCurrentpage()?.index && loader is HttpPageLoader) {
                    loader.boostPage(page)
                } else {
                    loader?.retryPage(page)
                }

                retried++
            }

        toast(pluralStringResource(SYMR.plurals.eh_retry_toast, retried, retried))
    }

    private fun exhBoostPage() {
        viewModel.state.value.viewer ?: return
        val curPage = exhCurrentpage() ?: run {
            toast(SYMR.strings.eh_boost_page_invalid)
            return
        }

        if (curPage.status is Page.State.Error) {
            toast(SYMR.strings.eh_boost_page_errored)
        } else if (curPage.status == Page.State.LoadPage || curPage.status == Page.State.DownloadImage) {
            toast(SYMR.strings.eh_boost_page_downloading)
        } else if (curPage.status == Page.State.Ready) {
            toast(SYMR.strings.eh_boost_page_downloaded)
        } else {
            val loader = (viewModel.state.value.viewerChapters?.currChapter?.pageLoader as? HttpPageLoader)
            if (loader != null) {
                loader.boostPage(curPage)
                toast(SYMR.strings.eh_boost_boosted)
            } else {
                toast(SYMR.strings.eh_boost_invalid_loader)
            }
        }
    }

    private fun exhCurrentpage(): ReaderPage? {
        val viewer = viewModel.state.value.viewer
        val currentPage = (((viewer as? PagerViewer)?.currentPage ?: (viewer as? WebtoonViewer)?.currentPage) as? ReaderPage)?.index
        return currentPage?.let { viewModel.state.value.viewerChapters?.currChapter?.pages?.getOrNull(it) }
    }

    fun reloadChapters(doublePages: Boolean, force: Boolean = false) {
        val viewer = viewModel.state.value.viewer as? PagerViewer ?: return
        viewer.updateShifting()
        if (!force && viewer.config.autoDoublePages) {
            setDoublePageMode(viewer)
        } else {
            viewer.config.doublePages = doublePages
            viewModel.setDoublePages(viewer.config.doublePages)
        }
        val currentChapter = viewModel.state.value.currentChapter
        if (doublePages) {
            // If we're moving from singe to double, we want the current page to be the first page
            val currentPage = viewModel.state.value.currentPage
            viewer.config.shiftDoublePage = (
                currentPage + (currentChapter?.pages?.take(currentPage)?.count { it.fullPage || it.isolatedPage } ?: 0)
                ) % 2 != 0
        }
        viewModel.state.value.viewerChapters?.let {
            viewer.setChaptersInternal(it)
        }
    }

    private fun setDoublePageMode(viewer: PagerViewer) {
        val currentOrientation = resources.configuration.orientation
        // A paired holder renders only its first page in split mode, dropping the sibling.
        viewer.config.doublePages = currentOrientation == Configuration.ORIENTATION_LANDSCAPE &&
            !viewer.config.dualPageSplit
        viewModel.setDoublePages(viewer.config.doublePages)
    }

    private fun shiftDoublePages() {
        val viewer = viewModel.state.value.viewer as? PagerViewer ?: return
        viewer.config.let { config ->
            config.shiftDoublePage = !config.shiftDoublePage
            viewModel.state.value.viewerChapters?.let {
                viewer.updateShifting()
                viewer.setChaptersInternal(it)
                invalidateOptionsMenu()
            }
        }
    }
    // EXH <--

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen().get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    // KMK -->
    private var sampledChapter: ReaderChapter? = null
    private var stripSample = StripSample(0)

    internal fun samplePageShape(viewer: Viewer, page: ReaderPage): Boolean {
        val current = viewModel.state.value
        return current.viewer === viewer && current.currentChapter === page.chapter &&
            page.chapter.pages?.getOrNull(page.index) === page &&
            stripSample.needs(page.index) && viewModel.canDetectPageShape()
    }

    internal fun onPageShape(viewer: Viewer, page: ReaderPage, shape: StripShape) {
        if (!samplePageShape(viewer, page)) return
        stripSample.record(page.index, shape)
        checkPageShape(viewer)
    }

    // Image callbacks may arrive out of order, for a neighbour or during layout.
    internal fun checkPageShape(viewer: Viewer) {
        val chapter = sampledChapter ?: return
        if (!stripSample.matches(chapter.requestedPage)) return
        viewer.getView().post {
            val current = viewModel.state.value
            if (isFinishing || isDestroyed || current.viewer !== viewer || current.currentChapter !== chapter ||
                current.isLoadingAdjacentChapter
            ) {
                return@post
            }
            val selected = when (viewer) {
                is PagerViewer -> if (viewer.isIdle) viewer.currentPage else null
                is WebtoonViewer -> if (viewer.recycler.scrollState == androidx.recyclerview.widget.RecyclerView.SCROLL_STATE_IDLE) viewer.currentPage else null
                else -> null
            } as? ReaderPage ?: return@post
            if (selected.chapter !== chapter || selected.index != current.currentPage - 1 ||
                chapter.pages?.getOrNull(selected.index) !== selected || !stripSample.matches(selected.index)
            ) {
                return@post
            }
            if (viewModel.acceptStripShape()) refreshInheritedMode()
        }
    }

    private fun refreshInheritedMode() {
        val current = viewModel.state.value
        val viewer = current.viewer ?: return
        val choice = viewModel.resolveReadingMode()
        if (choice == current.modeChoice) return
        if (choice.mode == current.modeChoice.mode) {
            viewModel.onViewerLoaded(viewer, choice)
            return
        }
        val chapters = current.viewerChapters
        if (chapters != null && current.currentPage > 0) chapters.currChapter.requestedPage = current.currentPage - 1
        updateViewer()
        chapters?.let(::setChapters)
    }
    // KMK <--

    /**
     * Called from the presenter when a manga is ready. Used to instantiate the appropriate viewer.
     */
    private fun updateViewer() {
        val prevViewer = viewModel.state.value.viewer
        // KMK -->
        val choice = viewModel.resolveReadingMode()
        val newViewer = ReadingMode.toViewer(
            choice.mode.flagValue,
            // KMK <--
            this,
            // KMK -->
            seedColor = seedColorStatic()?.toArgb(),
            // KMK <--
        )

        if (window.sharedElementEnterTransition is MaterialContainerTransform) {
            // Wait until transition is complete to avoid crash on API 26
            window.sharedElementEnterTransition.doOnEnd {
                setOrientation(viewModel.getMangaOrientation())
            }
        } else {
            setOrientation(viewModel.getMangaOrientation())
        }

        // Destroy previous viewer if there was one
        if (prevViewer != null) {
            prevViewer.destroy()
            binding.viewerContainer.removeAllViews()
        }
        // KMK -->
        viewModel.onViewerLoaded(newViewer, choice)
        // KMK <--
        updateViewerInset(readerPreferences.fullscreen().get(), readerPreferences.drawUnderCutout().get())
        binding.viewerContainer.addView(newViewer.getView())

        // SY -->
        if (newViewer is PagerViewer) {
            if (readerPreferences.pageLayout().get() == PagerConfig.PageLayout.AUTOMATIC) {
                setDoublePageMode(newViewer)
            }
            viewModel.state.value.lastShiftDoubleState?.let { newViewer.config.shiftDoublePage = it }
        }

        // SY <--
        // KMK -->
        if (readerPreferences.showReadingMode().get()) {
            if (choice.automatic) {
                readingModeToast?.cancel()
                readingModeToast = toast(KMR.strings.takimi_auto_strip_active)
            } else {
                showReadingModeToast(choice.mode.flagValue)
            }
        }
        // KMK <--

        loadingIndicator = ReaderProgressIndicator(
            context = this,
            // KMK -->
            seedColor = seedColorStatic()?.toArgb(),
            // KMK <--
        )
        binding.readerContainer.addView(loadingIndicator)

        startPostponedEnterTransition()
    }

    private fun openMangaScreen() {
        viewModel.manga?.id?.let { id ->
            startActivity(
                Intent(this, MainActivity::class.java).apply {
                    action = Constants.SHORTCUT_MANGA
                    putExtra(Constants.MANGA_EXTRA, id)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
            )
        }
    }

    private fun openChapterInWebView() {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        assistUrl?.let {
            val intent = WebViewActivity.newIntent(this@ReaderActivity, it, source.id, manga.title)
            startActivity(intent)
        }
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            val intent = it.toUri().toShareIntent(this, type = "text/plain")
            startActivity(intent)
        }
    }

    private fun showReadingModeToast(mode: Int) {
        try {
            readingModeToast?.cancel()
            readingModeToast = toast(ReadingMode.fromPreference(mode).stringRes)
        } catch (_: ArrayIndexOutOfBoundsException) {
            logcat(LogPriority.ERROR) { "Unknown reading mode: $mode" }
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    @SuppressLint("RestrictedApi")
    private fun setChapters(viewerChapters: ViewerChapters) {
        binding.readerContainer.removeView(loadingIndicator)
        // SY -->
        val state = viewModel.state.value
        if (state.indexChapterToShift != null && state.indexPageToShift != null) {
            viewerChapters.currChapter.pages?.find {
                it.index == state.indexPageToShift && it.chapter.chapter.id == state.indexChapterToShift
            }?.let {
                (viewModel.state.value.viewer as? PagerViewer)?.updateShifting(it)
            }
            viewModel.setIndexChapterToShift(null)
            viewModel.setIndexPageToShift(null)
        } else if (state.lastShiftDoubleState != null) {
            val currentChapter = viewerChapters.currChapter
            (viewModel.state.value.viewer as? PagerViewer)?.config?.shiftDoublePage = (
                currentChapter.requestedPage +
                    (
                        currentChapter.pages?.take(currentChapter.requestedPage)
                            ?.count { it.fullPage || it.isolatedPage } ?: 0
                        )
                ) % 2 != 0
        }
        // SY <--

        // KMK -->
        if (sampledChapter !== viewerChapters.currChapter) {
            sampledChapter = viewerChapters.currChapter
            stripSample = StripSample(viewerChapters.currChapter.requestedPage)
        }
        // KMK <--
        viewModel.state.value.viewer?.setChapters(viewerChapters)

        lifecycleScope.launchIO {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }

        // AM (DISCORD) -->
        updateDiscordRPC(exitingReader = false)
        // <-- AM (DISCORD)
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        val viewer = viewModel.state.value.viewer ?: return
        val currentChapter = viewModel.state.value.currentChapter ?: return
        val page = currentChapter.pages?.getOrNull(index) ?: return
        viewer.moveToPage(page)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The loading indicator is part of the reader overlay.
     */
    private fun loadNextChapter() {
        lifecycleScope.launch {
            // KMK -->
            if (viewModel.loadNextChapter()) moveToPageIndex(0)
            // KMK <--
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The loading indicator is part of the reader overlay.
     */
    private fun loadPreviousChapter() {
        lifecycleScope.launch {
            // KMK -->
            if (viewModel.loadPreviousChapter()) moveToPageIndex(0)
            // KMK <--
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    fun onPageSelected(page: ReaderPage, hasExtraPage: Boolean = false) {
        if (selectedImagePage !== page) {
            clearSelectedImageTiming()
            selectedImagePage = page
            selectedImageTiming = eu.kanade.tachiyomi.data.library.TakimiTimings.begin(
                eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.READER_SELECTED_IMAGE,
            )
        }
        // SY -->
        val currentPageText = if (hasExtraPage) {
            val invertDoublePage = (viewModel.state.value.viewer as? PagerViewer)?.config?.invertDoublePages ?: false
            if ((resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_LTR) xor
                invertDoublePage
            ) {
                "${page.number}-${page.number + 1}"
            } else {
                "${page.number + 1}-${page.number}"
            }
        } else {
            "${page.number}"
        }
        // SY <--
        viewModel.onPageSelected(page, /* SY --> */ currentPageText, hasExtraPage /* SY <-- */)
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage, /* SY --> */ extraPage: ReaderPage? = null /* SY <-- */) {
        viewModel.openPageDialog(page, /* SY --> */ extraPage /* SY <-- */)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) return
        lifecycleScope.launchIO { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    // TakimiSU -->
    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        when (ev?.actionMasked) {
            MotionEvent.ACTION_DOWN -> TakimiReaderSession.onUserTouchDown()
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> TakimiReaderSession.onUserTouchUp()
        }
        return super.dispatchTouchEvent(ev)
    }
    // TakimiSU <--

    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    fun onShareImageResult(uri: Uri, page: ReaderPage /* SY --> */, secondPage: ReaderPage? = null /* SY <-- */) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = // SY -->
            if (secondPage != null) {
                stringResource(
                    SYMR.strings.share_pages_info,
                    manga.title,
                    chapter.name,
                    if (resources.configuration.layoutDirection ==
                        View.LAYOUT_DIRECTION_LTR
                    ) {
                        "${page.number}-${page.number + 1}"
                    } else {
                        "${page.number + 1}-${page.number}"
                    },
                )
            } else {
                // SY <--
                stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number)
            },
        )
        startActivity(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    /**
     * Updates viewer inset depending on fullscreen reader preferences.
     */
    private fun updateViewerInset(fullscreen: Boolean, drawUnderCutout: Boolean) {
        if (!::binding.isInitialized) return
        val view = binding.viewerContainer

        view.applyInsetsPadding(ViewCompat.getRootWindowInsets(view), fullscreen, drawUnderCutout)
        ViewCompat.setOnApplyWindowInsetsListener(view) { view, windowInsets ->
            view.applyInsetsPadding(windowInsets, fullscreen, drawUnderCutout)
            windowInsets
        }
        // KMK -->
        ViewCompat.requestApplyInsets(view)
        // KMK <--
    }

    private fun View.applyInsetsPadding(
        windowInsets: WindowInsetsCompat?,
        fullscreen: Boolean,
        drawUnderCutout: Boolean,
    ) {
        // KMK -->
        val systemBars = if (fullscreen) 0 else WindowInsetsCompat.Type.systemBars()
        val cutout = if (drawUnderCutout) 0 else WindowInsetsCompat.Type.displayCutout()
        val insets = windowInsets?.getInsets(systemBars or cutout) ?: Insets.NONE
        setPadding(insets.left, insets.top, insets.right, insets.bottom)
        // KMK <--
    }

    /**
     * Class that handles the user preferences of the reader.
     */
    private inner class ReaderConfig {

        private fun getCombinedPaint(
            grayscale: Boolean,
            invertedColors: Boolean,
            scanPreset: ScanGpuPreset = ScanGpuPreset.OFF,
        ): Paint {
            return Paint().apply {
                colorFilter = ColorMatrixColorFilter(
                    ColorMatrix().apply {
                        if (grayscale) {
                            setSaturation(0f)
                        }
                        TakimiScanEnhancer.buildColorMatrix(scanPreset)?.let { postConcat(it) }
                        if (invertedColors) {
                            postConcat(
                                ColorMatrix(
                                    floatArrayOf(
                                        -1f, 0f, 0f, 0f, 255f,
                                        0f, -1f, 0f, 0f, 255f,
                                        0f, 0f, -1f, 0f, 255f,
                                        0f, 0f, 0f, 1f, 0f,
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        private val grayBackgroundColor = Color.rgb(0x20, 0x21, 0x25)

        /*
         * Initializes the reader subscriptions.
         */
        init {
            readerPreferences.readerTheme().changes()
                .onEach { theme ->
                    binding.readerContainer.setBackgroundColor(
                        when (theme) {
                            0 -> Color.WHITE
                            2 -> grayBackgroundColor
                            3 -> automaticBackgroundColor()
                            else -> Color.BLACK
                        },
                    )
                }
                .launchIn(lifecycleScope)

            preferences.displayProfile().changes()
                .onEach { setDisplayProfile(it) }
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.keepScreenOn().changes(),
                TakimiReaderSession.autoScrollActive,
                TakimiReaderSession.autoScrollPausedByButton,
            ) { keepPref, autoActive, autoPaused ->
                keepPref || (autoActive && !autoPaused)
            }
                .distinctUntilChanged()
                .onEach(::setKeepScreenOn)
                .launchIn(lifecycleScope)

            readerPreferences.customBrightness().changes()
                .onEach(::setCustomBrightness)
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.grayscale().changes(),
                readerPreferences.invertedColors().changes(),
                TakimiScanEnhancer.activeGpuPreset,
                TakimiScanEnhancer.manualAdjustments,
            ) { grayscale, invertedColors, scanPreset, manual ->
                setLayerPaint(grayscale, invertedColors, scanPreset, manual)
            }
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.fullscreen().changes(),
                readerPreferences.drawUnderCutout().changes(),
            ) { fullscreen, drawUnderCutout -> fullscreen to drawUnderCutout }
                .onEach { (fullscreen, drawUnderCutout) ->
                    updateViewerInset(fullscreen, drawUnderCutout)
                }
                .launchIn(lifecycleScope)

            // SY -->
            readerPreferences.pageLayout().changes()
                .drop(1)
                .onEach {
                    viewModel.setDoublePages(
                        (viewModel.state.value.viewer as? PagerViewer)
                            ?.config
                            ?.doublePages
                            ?: false,
                    )
                }
                .launchIn(lifecycleScope)

            readerPreferences.dualPageSplitPaged().changes()
                .drop(1)
                .onEach {
                    if (viewModel.state.value.viewer !is PagerViewer) return@onEach
                    reloadChapters(
                        !it &&
                            when (readerPreferences.pageLayout().get()) {
                                PagerConfig.PageLayout.DOUBLE_PAGES -> true
                                PagerConfig.PageLayout.AUTOMATIC ->
                                    resources.configuration.orientation ==
                                        Configuration.ORIENTATION_LANDSCAPE
                                else -> false
                            },
                        true,
                    )
                }
                .launchIn(lifecycleScope)
            // SY <--
        }

        /**
         * Picks background color for [ReaderActivity] based on light/dark theme preference
         */
        private fun automaticBackgroundColor(): Int {
            return if (baseContext.isNightMode()) {
                grayBackgroundColor
            } else {
                Color.WHITE
            }
        }

        /**
         * Sets the display profile to [path].
         */
        private fun setDisplayProfile(path: String) {
            val file = UniFile.fromUri(baseContext, path.toUri())
            if (file != null && file.exists()) {
                val inputStream = file.openInputStream()
                val outputStream = ByteArrayOutputStream()
                inputStream.use { input ->
                    outputStream.use { output ->
                        input.copyTo(output)
                    }
                }
                val data = outputStream.toByteArray()
                SubsamplingScaleImageView.setDisplayProfile(data)
                TachiyomiImageDecoder.displayProfile = data
            }
        }

        /**
         * Sets the keep screen on mode according to [enabled].
         */
        private fun setKeepScreenOn(enabled: Boolean) {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        /**
         * Sets the custom brightness overlay according to [enabled].
         */
        private var customBrightnessJob: kotlinx.coroutines.Job? = null

        private fun setCustomBrightness(enabled: Boolean) {
            customBrightnessJob?.cancel()
            customBrightnessJob = null
            if (enabled) {
                customBrightnessJob = readerPreferences.customBrightnessValue().changes()
                    .sample(100)
                    .onEach(::setCustomBrightnessValue)
                    .launchIn(lifecycleScope)
            } else {
                setCustomBrightnessValue(0)
            }
        }

        /**
         * Sets the brightness of the screen. Range is [-75, 100].
         * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
         * From 1 to 100 it sets that value as brightness.
         * 0 sets system brightness and hides the overlay.
         */
        private fun setCustomBrightnessValue(value: Int) {
            // Calculate and set reader brightness.
            val readerBrightness = when {
                value > 0 -> {
                    value / 100f
                }
                value < 0 -> {
                    0.01f
                }
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = window.attributes.apply { screenBrightness = readerBrightness }

            viewModel.setBrightnessOverlayValue(value)
        }
        private fun setLayerPaint(
            grayscale: Boolean,
            invertedColors: Boolean,
            scanPreset: ScanGpuPreset = ScanGpuPreset.OFF,
            manual: ScanManualAdjustments = TakimiScanEnhancer.manualAdjustments.value,
        ) {
            val paint = TakimiScanEnhancer.buildCombinedPaint(
                grayscale = grayscale,
                invertedColors = invertedColors,
                preset = scanPreset,
                manual = manual,
            )
            val layerType = if (paint != null) {
                android.view.View.LAYER_TYPE_HARDWARE
            } else {
                android.view.View.LAYER_TYPE_NONE
            }
            binding.viewerContainer.setLayerType(layerType, paint)
        }
    }

    // KMK -->
    /**
     * Updates the Discord Rich Presence (RPC) status based on the current reader activity.
     *
     * @param exitingReader A boolean flag indicating whether the user is exiting the reader.
     * If true, the Discord RPC status is set to the last used screen.
     * If false, the Discord RPC status is set to the current reader activity, displaying details such as the manga title, chapter number, and chapter title.
     */
    private fun updateDiscordRPC(exitingReader: Boolean) {
        if (!connectionsPreferences.enableDiscordRPC().get()) return

        DiscordRPCService.discordScope.launchIO {
            try {
                if (!exitingReader) {
                    val manga = viewModel.manga ?: return@launchIO
                    val chapter = viewModel.currentChapter ?: return@launchIO

                    DiscordRPCService.setReaderActivity(
                        context = this@ReaderActivity,
                        ReaderData(
                            incognitoMode = viewModel.incognitoMode,
                            mangaId = manga.id,
                            mangaTitle = manga.ogTitle,
                            thumbnailUrl = manga.thumbnailUrl.takeIf { UrlUtils.isOnlineUrl(it) } ?: manga.ogThumbnailUrl,
                            chapterNumber = if (connectionsPreferences.useChapterTitles().get()) {
                                chapter.name
                            } else {
                                chapter.chapterNumber.toString()
                            },
                            startTimestamp = System.currentTimeMillis(),
                        ),
                    )
                } else {
                    with(DiscordRPCService) {
                        setScreen(this@ReaderActivity)
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                logcat(LogPriority.ERROR) { "Error updating Discord RPC" }
            }
        }
    }
    // KMK <--
}
