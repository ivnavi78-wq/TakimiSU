package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.annotation.ColorInt
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updateMargins
import androidx.recyclerview.widget.RecyclerView
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.CruisePage
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiTextCruiseControl
import eu.kanade.tachiyomi.ui.reader.loader.HttpPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.StripShape
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.readPageBuffer
import eu.kanade.tachiyomi.ui.reader.viewer.readStripShape
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.dpToPx
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import okio.BufferedSource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Holder of the webtoon reader for a single page of a chapter.
 *
 * @param frame the root view for this holder.
 * @param viewer the webtoon viewer.
 * @constructor creates a new webtoon holder.
 */
class WebtoonPageHolder(
    private val frame: ReaderPageImageView,
    viewer: WebtoonViewer,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) : WebtoonBaseHolder(frame, viewer) {

    /**
     * Loading progress bar to indicate the current progress.
     */
    private val progressIndicator = createProgressIndicator()

    /**
     * Progress bar container. Needed to keep a minimum height size of the holder, otherwise the
     * adapter would create more views to fill the screen, which is not wanted.
     */
    private lateinit var progressContainer: ViewGroup

    /**
     * Error layout to show when the image fails to load.
     */
    private var errorLayout: ReaderErrorBinding? = null

    /**
     * Getter to retrieve the height of the recycler view.
     */
    private val parentHeight
        get() = viewer.recycler.height

    /**
     * Page of a chapter.
     */
    private var page: ReaderPage? = null

    private val scope = MainScope()

    /**
     * Job for loading the page.
     */
    private var loadJob: Job? = null
    // KMK -->
    private var pageShape: StripShape? = null
    // KMK <--
    // KMK -->
    private var cruisePage: CruisePage? = null

    internal fun textDensity(scope: CoroutineScope, top: Float, bottom: Float): Float {
        val stream = page?.stream ?: return 0f
        if (!frame.diagnosticImageReady) return 0f
        return cruisePage?.sample(scope, stream, top, bottom) ?: 0f
    }

    private fun clearCruisePage() {
        cruisePage?.cancel()
        cruisePage = null
    }
    // KMK <--

    init {
        refreshLayoutParams()

        frame.onImageLoaded = { onImageDecoded() }
        frame.onImageLoadError = { error -> setError(error) }
        frame.onScaleChanged = { viewer.activity.hideMenu() }
    }

    /**
     * Binds the given [page] with this view holder, subscribing to its state.
     */
    private var enoentRetriedUrl: String? = null
    private val skipBannerMarker = Any()

    fun bind(page: ReaderPage) {
        frame.recycle()
        this.page = page
        enoentRetriedUrl = null
        loadJob?.cancel()
        clearCruisePage()
        loadJob = scope.launch { loadPageAndProcessStatus() }
        refreshLayoutParams()
    }

    // KMK --> Update the existing RecyclerView params without dropping its holder reference.
    private fun refreshLayoutParams(hidden: Boolean = false) {
        val height = if (hidden) 1 else WRAP_CONTENT
        val bottom = if (hidden || viewer.isContinuous) 0 else 15.dpToPx
        frame.webtoonSidePadding = viewer.config.sidePadding
        val existing = frame.layoutParams as? RecyclerView.LayoutParams
        if (existing != null && existing.height == height && existing.bottomMargin == bottom) return
        frame.layoutParams = (existing ?: RecyclerView.LayoutParams(MATCH_PARENT, height)).also {
            it.height = height
            it.bottomMargin = bottom
        }
    }
    // KMK <--

    /**
     * Called when the view is recycled and added to the view pool.
     */
    override fun recycle() {
        loadJob?.cancel()
        loadJob = null
        clearCruisePage()
        enoentRetriedUrl = null
        page = null

        removeErrorLayout()
        frame.recycle()
        if (frame.layoutParams?.height == 1) {
            refreshLayoutParams()
        }
        progressIndicator.setProgress(0)
        progressContainer.isVisible = true
    }

    /**
     * Loads the page and processes changes to the page's status.
     *
     * Returns immediately if there is no page or the page has no PageLoader.
     * Otherwise, this function does not return. It will continue to process status changes until
     * the Job is cancelled.
     */
    private suspend fun loadPageAndProcessStatus() {
        val page = page ?: return
        val loader = page.chapter.pageLoader ?: return
        supervisorScope {
            launchIO {
                loader.loadPage(page)
            }
            page.statusFlow.collectLatest { state ->
                when (state) {
                    Page.State.Queue -> setQueued()
                    Page.State.LoadPage -> setLoading()
                    Page.State.DownloadImage -> {
                        setDownloading()
                        page.progressFlow.collectLatest { value ->
                            progressIndicator.setProgress(value)
                        }
                    }
                    Page.State.Ready -> setImage()
                    is Page.State.Error -> setError(state.error)
                }
            }
        }
    }

    /**
     * Called when the page is queued.
     */
    private fun setQueued() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is loading.
     */
    private fun setLoading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is downloading
     */
    private fun setDownloading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is ready.
     */
    private suspend fun setImage() {
        progressIndicator.setProgress(0)

        val curPage = page ?: return
        val streamFn = curPage.stream ?: return

        var pendingDisplay: Any? = null
        try {
            // KMK -->
            clearCruisePage()
            val continuous = viewer.isContinuous
            val sample = !continuous && viewer.activity.samplePageShape(viewer, curPage)
            var shape: StripShape? = null
            val requested = if (continuous) viewer.config.imageCropBorders else viewer.config.continuousCropBorders
            var cropBorders = requested && !continuous
            var renderedProfile: FloatArray? = null
            // KMK <--
            val (displayData, isAnimated) = withIOContext {
                val processingContext = currentCoroutineContext()
                val originalSource = try {
                    streamFn().readPageBuffer { processingContext.ensureActive() }
                } catch (e: java.io.FileNotFoundException) {
                    val failedUrl = curPage.imageUrl
                    val loader = curPage.chapter.pageLoader as? HttpPageLoader
                    if (!failedUrl.isNullOrBlank() && enoentRetriedUrl != failedUrl &&
                        loader?.tryRetryPage(curPage) == true
                    ) {
                        enoentRetriedUrl = failedUrl
                        return@withIOContext Pair(Unit, false)
                    }
                    throw e
                }
                pendingDisplay = originalSource
                // KMK -->
                val kind = ImageUtil.pageKind(originalSource)
                if (kind == ImageUtil.PageKind.UNKNOWN) return@withIOContext Pair(originalSource, false)
                val isAnimated = kind == ImageUtil.PageKind.ANIMATED
                if (sample) shape = originalSource.readStripShape(kind)
                // KMK <--
                val bannerFilterOn = Injekt.get<PreferenceStore>()
                    .getBoolean(TakimiBannerFilterStore.ENABLED_PREF_KEY, true).get()
                // KMK -->
                if (!isAnimated && bannerFilterOn && TakimiBannerFilterStore.isBlocked(
                        originalSource,
                        curPage.chapter.chapter.scanlator,
                        curPage.index,
                        curPage.chapter.pages?.size ?: -1,
                    )
                ) {
                    originalSource.close()
                    pendingDisplay = null
                    return@withIOContext Pair(skipBannerMarker, false)
                }
                // KMK <--
                val rawSource = if (isAnimated) originalSource else process(originalSource)
                if (rawSource !== originalSource) originalSource.close()
                pendingDisplay = rawSource
                val cruise = !isAnimated && TakimiTextCruiseControl.isEnabled()
                val data: Any = if (!isAnimated) {
                    eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.processImageForDisplay(
                        resources = context.resources,
                        imageSource = rawSource,
                        isWebtoon = true,
                        skipAnimatedCheck = true,
                        checkActive = { processingContext.ensureActive() },
                        // KMK -->
                        onFinalBitmap = if (cruise) {
                            { bmp ->
                                renderedProfile = CruisePage.fromRenderedBitmap(bmp) { processingContext.ensureActive() }
                            }
                        } else {
                            null
                        },
                        // KMK <--
                    )
                } else {
                    rawSource
                }
                pendingDisplay = data
                // KMK --> A split/rotated page no longer shares the coordinates of the file on disk.
                if (data === rawSource) {
                    renderedProfile = if (cruise && rawSource !== originalSource) {
                        CruisePage.fromTransformed(rawSource)
                    } else {
                        null
                    }
                }
                // KMK <--
                // KMK --> Guard both SSIV and Coil before either decoder can crop the strip.
                if (requested && continuous && !isAnimated && data is BufferedSource && rawSource === originalSource) {
                    cropBorders = WebtoonBorderCrop.canCrop(data) { processingContext.ensureActive() }
                }
                // KMK <--
                Pair(data, isAnimated)
            }
            if (page !== curPage || displayData === Unit) return
            if (displayData === skipBannerMarker) {
                withUIContext {
                    progressContainer.isVisible = false
                    removeErrorLayout()
                    frame.recycle()
                    // KMK -->
                    refreshLayoutParams(hidden = true)
                    // KMK <--
                }
                return
            }
            withUIContext {
                if (page !== curPage) return@withUIContext
                if (frame.layoutParams?.height == 1) {
                    refreshLayoutParams()
                }
                val imgConfig = ReaderPageImageView.Config(
                    zoomDuration = viewer.config.doubleTapAnimDuration,
                    minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_FIT_WIDTH,
                    // KMK -->
                    cropBorders = cropBorders,
                    // KMK <--
                )
                if (page !== curPage) return@withUIContext
                // KMK -->
                pageShape = shape
                if (!isAnimated) cruisePage = CruisePage(renderedProfile)
                // KMK <--
                pendingDisplay = null // Ownership passes to the image view.
                when (displayData) {
                    is android.graphics.drawable.BitmapDrawable -> frame.setImage(displayData, imgConfig)
                    is BufferedSource -> frame.setImage(displayData, isAnimated, imgConfig)
                }
                removeErrorLayout()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            withUIContext {
                if (page === curPage) setError(e)
            }
        } finally {
            when (val pending = pendingDisplay) {
                is android.graphics.drawable.BitmapDrawable -> pending.bitmap.recycle()
                is BufferedSource -> pending.close()
            }
        }
    }

    private fun process(imageSource: BufferedSource): BufferedSource {
        if (viewer.config.dualPageRotateToFit) {
            return rotateDualPage(imageSource)
        }

        if (viewer.config.dualPageSplit) {
            val isDoublePage = ImageUtil.isWideImage(imageSource)
            if (isDoublePage) {
                val upperSide = if (viewer.config.dualPageInvert) ImageUtil.Side.LEFT else ImageUtil.Side.RIGHT
                return ImageUtil.splitAndMerge(imageSource, upperSide)
            }
        }

        return imageSource
    }

    private fun rotateDualPage(imageSource: BufferedSource): BufferedSource {
        val isDoublePage = ImageUtil.isWideImage(imageSource)
        return if (isDoublePage) {
            val rotation = if (viewer.config.dualPageRotateToFitInvert) -90f else 90f
            ImageUtil.rotateImage(imageSource, rotation)
        } else {
            imageSource
        }
    }

    /**
     * Called when the page has an error.
     */
    private fun setError(error: Throwable?) {
        progressContainer.isVisible = false
        initErrorLayout(error)
    }

    /**
     * Called when the image is decoded and going to be displayed.
     */
    internal fun reportDiagnosticReady() {
        if (frame.diagnosticImageReady && frame.isShown) {
            page?.let(viewer.activity::onDiagnosticSelectedImageReady)
        }
    }

    private fun onImageDecoded() {
        // KMK -->
        val current = page
        if (current != null) pageShape?.let { viewer.activity.onPageShape(viewer, current, it) }
        // KMK <--
        viewer.activity.onDiagnosticImageDecoded()
        reportDiagnosticReady()
        progressContainer.isVisible = false
        removeErrorLayout()
    }

    /**
     * Creates a new progress bar.
     */
    private fun createProgressIndicator(): ReaderProgressIndicator {
        progressContainer = FrameLayout(context)
        frame.addView(progressContainer, MATCH_PARENT, parentHeight)

        val progress = ReaderProgressIndicator(
            context,
            // KMK -->
            seedColor = seedColor,
            // KMK <--
        ).apply {
            updateLayoutParams<FrameLayout.LayoutParams> {
                updateMargins(top = parentHeight / 4)
            }
        }
        progressContainer.addView(progress)
        return progress
    }

    /**
     * Initializes a button to retry pages.
     */
    private fun initErrorLayout(error: Throwable?): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), frame, true)
            errorLayout?.root?.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, (parentHeight * 0.8).toInt())
            errorLayout?.actionRetry?.setOnClickListener {
                page?.let { it.chapter.pageLoader?.retryPage(it) }
            }
        }

        val imageUrl = page?.imageUrl
        errorLayout?.actionOpenInWebView?.isVisible = imageUrl != null
        if (imageUrl != null) {
            if (imageUrl.startsWith("http", true)) {
                errorLayout?.actionOpenInWebView?.setOnClickListener {
                    val sourceId = viewer.activity.viewModel.manga?.source

                    val intent = WebViewActivity.newIntent(context, imageUrl, sourceId)
                    context.startActivity(intent)
                }
            }
        }

        errorLayout?.errorMessage?.text = with(context) { error?.formattedMessage }
            ?: context.stringResource(MR.strings.decode_image_error)

        return errorLayout!!
    }

    /**
     * Removes the decode error layout from the holder, if found.
     */
    private fun removeErrorLayout() {
        errorLayout?.let {
            frame.removeView(it.root)
            errorLayout = null
        }
    }
}
