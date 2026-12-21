package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.view.LayoutInflater
import androidx.annotation.ColorInt
import androidx.core.view.isVisible
import eu.kanade.presentation.util.formattedMessage
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.StripShape
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.readPageBuffer
import eu.kanade.tachiyomi.ui.reader.viewer.readStripShape
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import okio.BufferedSource
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import kotlin.math.max

/**
 * View of the ViewPager that contains a page of a chapter.
 */
@SuppressLint("ViewConstructor")
class PagerPageHolder(
    readerThemedContext: Context,
    val viewer: PagerViewer,
    val page: ReaderPage,
    private var extraPage: ReaderPage? = null,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) : ReaderPageImageView(readerThemedContext), ViewPagerAdapter.PositionableView {

    /**
     * Item that identifies this view. Needed by the adapter to not recreate views.
     */
    override val item
        get() = page to extraPage

    /**
     * Loading progress bar to indicate the current progress.
     */
    private var progressIndicator: ReaderProgressIndicator? = null // = ReaderProgressIndicator(readerThemedContext)

    /**
     * Error layout to show when the image fails to load.
     */
    private var errorLayout: ReaderErrorBinding? = null

    private val scope = MainScope()

    /**
     * Job for loading the page and processing changes to the page's status.
     */
    private var loadJob: Job? = null
    // KMK -->
    private var pageShape: StripShape? = null
    // KMK <--

    // KMK -->
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (loadJob?.isActive != true) {
            loadJob = scope.launch { loadPages() }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        loadJob?.cancel()
        loadJob = null
        recycle()
    }
    // KMK <--

    private fun initProgressIndicator() {
        if (progressIndicator == null) {
            progressIndicator = ReaderProgressIndicator(
                context = context,
                // KMK -->
                seedColor = seedColor,
                // KMK <--
            )
            addView(progressIndicator)
        }
    }

    // KMK -->
    /** Both requests run concurrently, but only one collector may publish a spread. */
    private suspend fun loadPages() = supervisorScope {
        val firstLoader = page.chapter.pageLoader ?: return@supervisorScope
        val second = extraPage?.takeUnless { viewer.config.dualPageSplit }
        launchIO { firstLoader.loadPage(page) }
        val display = if (second == null) {
            page.statusFlow.map { page to it }
        } else {
            launchIO { second.chapter.pageLoader?.loadPage(second) }
            combine(page.statusFlow, second.statusFlow) { firstState, secondState ->
                when {
                    extraPage !== second || firstState is Page.State.Error -> page to firstState
                    secondState is Page.State.Error -> second to secondState
                    firstState != Page.State.Ready -> page to firstState
                    secondState != Page.State.Ready -> second to secondState
                    else -> page to Page.State.Ready
                }
            }
        }
        display.distinctUntilChanged().collectLatest { (owner, state) ->
            when (state) {
                Page.State.Ready -> setImage()
                is Page.State.Error -> setError(state.error, owner)
                else -> {
                    initProgressIndicator()
                    progressIndicator?.show()
                    removeErrorLayout()
                    if (state == Page.State.DownloadImage) {
                        owner.progressFlow.collect { progressIndicator?.setProgress(it) }
                    }
                }
            }
        }
    }
    // KMK <--

    /**
     * Called when the page is ready.
     */
    private suspend fun setImage() {
        if (extraPage == null) {
            progressIndicator?.setProgress(0)
        } else {
            progressIndicator?.setProgress(95)
        }

        val streamFn = page.stream ?: return
        val streamFn2 = extraPage?.stream
        // KMK -->
        val sample = viewer.activity.samplePageShape(viewer, page)
        var shape: StripShape? = null
        // KMK <--

        var pendingSource: BufferedSource? = null
        try {
            val (source, isAnimated, background) = withIOContext {
                val processingContext = currentCoroutineContext()
                // KMK -->
                val first = streamFn().readPageBuffer { processingContext.ensureActive() }
                if (sample) shape = first.readStripShape()
                val rawItemSource = if (viewer.config.dualPageSplit) {
                    process(item.first, first)
                } else {
                    val second = streamFn2?.invoke()?.readPageBuffer { processingContext.ensureActive() }
                    mergePages(first, second)
                }
                pendingSource = rawItemSource
                val itemSource = eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer.processImageSource(
                    imageSource = rawItemSource,
                    isWebtoon = false,
                    checkActive = { processingContext.ensureActive() },
                )
                pendingSource = itemSource
                val isAnimated = ImageUtil.isAnimatedAndSupported(itemSource)
                val background = if (!isAnimated && viewer.config.automaticBackground) {
                    ImageUtil.chooseBackground(context, itemSource.peek())
                } else {
                    null
                }
                Triple(itemSource, isAnimated, background)
                // KMK <--
            }
            withUIContext {
                // KMK -->
                pageShape = shape
                // KMK <--
                pendingSource = null // Image view now owns the stream.
                setImage(
                    source,
                    isAnimated,
                    Config(
                        zoomDuration = viewer.config.doubleTapAnimDuration,
                        minimumScaleType = viewer.config.imageScaleType,
                        cropBorders = viewer.config.imageCropBorders,
                        zoomStartPosition = viewer.config.imageZoomType,
                        landscapeZoom = viewer.config.landscapeZoom,
                        // KMK -->
                        disableZoomIn = viewer.config.disableZoomIn,
                        doubleTapZoom = viewer.config.doubleTapZoom,
                        landscapeZoomScaleType = viewer.config.landscapeZoomScaleType,
                        // KMK <--
                    ),
                )
                if (!isAnimated) {
                    pageBackground = background
                }
                removeErrorLayout()
            }
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e)
            withUIContext {
                setError(e)
            }
        } finally {
            pendingSource?.close()
        }
    }

    private fun process(page: ReaderPage, imageSource: BufferedSource): BufferedSource {
        if (viewer.config.dualPageRotateToFit) {
            return rotateDualPage(imageSource)
        }

        if (!viewer.config.dualPageSplit) {
            return imageSource
        }

        if (page is InsertPage) {
            return splitInHalf(imageSource)
        }

        val isDoublePage = ImageUtil.isWideImage(imageSource)
        if (!isDoublePage) {
            return imageSource
        }

        onPageSplit(page)

        return splitInHalf(imageSource)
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

    private fun mergePages(imageSource: BufferedSource, imageSource2: BufferedSource?): BufferedSource {
        // Handle adding a center margin to wide images if requested
        if (imageSource2 == null) {
            return handleWideImage(imageSource)
        }

        if (page.fullPage) {
            imageSource2.close()
            return imageSource
        }
        // KMK -->
        if (ImageUtil.pageKind(imageSource) != ImageUtil.PageKind.STATIC) {
            imageSource2.close()
            page.fullPage = true
            splitDoublePages()
            return imageSource
        } else if (ImageUtil.pageKind(imageSource2) != ImageUtil.PageKind.STATIC) {
            imageSource2.close()
            page.isolatedPage = true
            extraPage?.fullPage = true
            splitDoublePages()
            return imageSource
        }

        // KMK <--
        val imageBitmap = decodeImage(imageSource)
        if (imageBitmap == null) {
            imageSource2.close()
            page.fullPage = true
            splitDoublePages()
            logcat(LogPriority.ERROR) { "Cannot combine pages" }
            return imageSource
        }

        scope.launch { progressIndicator?.setProgress(96) }
        if (imageBitmap.height < imageBitmap.width) {
            imageBitmap.recycle()
            imageSource2.close()
            page.fullPage = true
            splitDoublePages()
            return imageSource
        }

        val imageBitmap2 = decodeImage(imageSource2)
        if (imageBitmap2 == null) {
            imageBitmap.recycle()
            imageSource2.close()
            extraPage?.fullPage = true
            page.isolatedPage = true
            splitDoublePages()
            logcat(LogPriority.ERROR) { "Cannot combine pages" }
            return imageSource
        }

        scope.launch { progressIndicator?.setProgress(97) }
        if (imageBitmap2.height < imageBitmap2.width) {
            imageBitmap.recycle()
            imageBitmap2.recycle()
            imageSource2.close()
            extraPage?.fullPage = true
            page.isolatedPage = true
            splitDoublePages()
            return imageSource
        }

        val isLTR = (viewer !is R2LPagerViewer) xor viewer.config.invertDoublePages
        val centerMargin = calculateCenterMargin(imageBitmap.height, imageBitmap2.height)

        return try {
            val merged = ImageUtil.mergeBitmaps(imageBitmap, imageBitmap2, isLTR, centerMargin, viewer.config.pageCanvasColor) {
                updateProgress(it)
            }
            imageSource.close()
            merged
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            // KMK --> A spread can exceed the budget even when its two pages fit individually.
            if (e !is Exception && e !is OutOfMemoryError) throw e
            page.fullPage = true
            splitDoublePages()
            imageSource
            // KMK <--
        } finally {
            imageSource2.close()
            imageBitmap.recycle()
            imageBitmap2.recycle()
        }
    }

    private fun handleWideImage(imageSource: BufferedSource): BufferedSource {
        return if (
            // KMK -->
            ImageUtil.pageKind(imageSource) == ImageUtil.PageKind.STATIC &&
            // KMK <--
            ImageUtil.isWideImage(imageSource) &&
            viewer.config.centerMarginType and PagerConfig.CenterMarginType.WIDE_PAGE_CENTER_MARGIN > 0 &&
            !viewer.config.imageCropBorders
        ) {
            ImageUtil.addHorizontalCenterMargin(imageSource, height, context)
        } else {
            imageSource
        }
    }

    private fun decodeImage(imageSource: BufferedSource): Bitmap? {
        return try {
            ImageUtil.decodeSpreadPage { imageSource.peek().inputStream() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e) { "Cannot decode image" }
            null
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    private fun calculateCenterMargin(height: Int, height2: Int): Int {
        return if (viewer.config.centerMarginType and PagerConfig.CenterMarginType.DOUBLE_PAGE_CENTER_MARGIN > 0 &&
            !viewer.config.imageCropBorders
        ) {
            96 / (this.height.coerceAtLeast(1) / max(height, height2).coerceAtLeast(1)).coerceAtLeast(1)
        } else {
            0
        }
    }

    private fun updateProgress(progress: Int) {
        scope.launch {
            if (progress == 100) {
                progressIndicator?.hide()
            } else {
                progressIndicator?.setProgress(progress)
            }
        }
    }

    private fun splitDoublePages() {
        scope.launch {
            delay(100)
            viewer.splitDoublePages(page)
            if (extraPage?.fullPage == true || page.fullPage) {
                extraPage = null
            }
        }
    }

    private fun splitInHalf(imageSource: BufferedSource): BufferedSource {
        var side = when {
            viewer is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.RIGHT
            viewer !is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.LEFT
            viewer is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.LEFT
            viewer !is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.RIGHT
            else -> error("We should choose a side!")
        }

        if (viewer.config.dualPageInvert) {
            side = when (side) {
                ImageUtil.Side.RIGHT -> ImageUtil.Side.LEFT
                ImageUtil.Side.LEFT -> ImageUtil.Side.RIGHT
            }
        }

        val sideMargin = if ((viewer.config.centerMarginType and PagerConfig.CenterMarginType.DOUBLE_PAGE_CENTER_MARGIN) >
            0 &&
            viewer.config.doublePages &&
            !viewer.config.imageCropBorders
        ) {
            48
        } else {
            0
        }

        return ImageUtil.splitInHalf(imageSource, side, sideMargin)
    }

    private fun onPageSplit(page: ReaderPage) {
        val newPage = InsertPage(page)
        viewer.onPageSplit(page, newPage)
    }

    /**
     * Called when the page has an error.
     */
    private fun setError(error: Throwable?, failed: ReaderPage = page) {
        progressIndicator?.hide()
        showErrorLayout(error, failed)
    }

    internal fun reportDiagnosticReady() {
        if (diagnosticImageReady && isShown) viewer.activity.onDiagnosticSelectedImageReady(page)
    }

    override fun onImageLoaded() {
        super.onImageLoaded()
        // KMK -->
        pageShape?.let { viewer.activity.onPageShape(viewer, page, it) }
        // KMK <--
        viewer.activity.onDiagnosticImageDecoded()
        reportDiagnosticReady()
        progressIndicator?.hide()
    }

    /**
     * Called when an image fails to decode.
     */
    override fun onImageLoadError(error: Throwable?) {
        super.onImageLoadError(error)
        setError(error)
    }

    /**
     * Called when an image is zoomed in/out.
     */
    override fun onScaleChanged(newScale: Float) {
        super.onScaleChanged(newScale)
        viewer.activity.hideMenu()
    }

    // KMK -->
    private fun showErrorLayout(error: Throwable?, failed: ReaderPage): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), this, true)
            errorLayout?.actionRetry?.viewer = viewer
        }
        errorLayout?.actionRetry?.setOnClickListener {
            failed.chapter.pageLoader?.retryPage(failed)
        }
        val url = failed.imageUrl?.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
        errorLayout?.actionOpenInWebView?.apply {
            isVisible = url != null
            if (url != null) {
                viewer = this@PagerPageHolder.viewer
                setOnClickListener {
                    val sourceId = this@PagerPageHolder.viewer.activity.viewModel.manga?.source
                    context.startActivity(WebViewActivity.newIntent(context, url, sourceId))
                }
            } else {
                setOnClickListener(null)
            }
        }
        // KMK <--

        errorLayout?.errorMessage?.text = with(context) { error?.formattedMessage }
            ?: context.stringResource(MR.strings.decode_image_error)

        errorLayout?.root?.isVisible = true
        return errorLayout!!
    }

    /**
     * Removes the decode error layout from the holder, if found.
     */
    private fun removeErrorLayout() {
        errorLayout?.let { removeView(it.root) }
        errorLayout = null
    }
}
