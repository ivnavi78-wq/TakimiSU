package eu.kanade.tachiyomi.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Crop
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Calendar
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class SleepTimerMode {
    OFF,
    MINUTES,
    END_OF_CHAPTER,
}

enum class CaptureOverlayMode {
    OCR,
    CROP_PANEL,
}

object TakimiReaderSession {
    const val SHOW_ETA_PREF_KEY = "takimisu_reader_show_eta_v1"
    const val AUTOSCROLL_SPEED_PREF_KEY = "takimisu_reader_autoscroll_speed_v1"
    const val NIGHT_ENABLED_PREF_KEY = "takimisu_reader_night_enabled_v1"
    const val NIGHT_START_HOUR_PREF_KEY = "takimisu_reader_night_start_hour_v1"
    const val NIGHT_END_HOUR_PREF_KEY = "takimisu_reader_night_end_hour_v1"
    const val NIGHT_ALPHA_PREF_KEY = "takimisu_reader_night_alpha_v1"
    const val NIGHT_WARM_PREF_KEY = "takimisu_reader_night_warm_v1"

    private val _dialogOpen = MutableStateFlow(false)
    val dialogOpen: StateFlow<Boolean> = _dialogOpen.asStateFlow()

    private val _mode = MutableStateFlow(SleepTimerMode.OFF)
    val mode: StateFlow<SleepTimerMode> = _mode.asStateFlow()

    private val _remainingSeconds = MutableStateFlow(0)
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val _expiredDialogOpen = MutableStateFlow(false)
    val expiredDialogOpen: StateFlow<Boolean> = _expiredDialogOpen.asStateFlow()

    private val _autoScrollActive = MutableStateFlow(false)
    val autoScrollActive: StateFlow<Boolean> = _autoScrollActive.asStateFlow()

    private val _autoScrollPausedByButton = MutableStateFlow(false)
    val autoScrollPausedByButton: StateFlow<Boolean> = _autoScrollPausedByButton.asStateFlow()

    private val _autoScrollSpeed = MutableStateFlow(1.5f)
    val autoScrollSpeed: StateFlow<Float> = _autoScrollSpeed.asStateFlow()

    private val _ocrActive = MutableStateFlow(false)
    val ocrActive: StateFlow<Boolean> = _ocrActive.asStateFlow()

    private val _ocrHistory = MutableStateFlow<List<OcrTranslationResult>>(emptyList())
    val ocrHistory: StateFlow<List<OcrTranslationResult>> = _ocrHistory.asStateFlow()

    @Volatile
    private var activeMangaId = -1L

    @Volatile
    private var fingerDown = false

    @Volatile
    private var touchResumeAtMillis = 0L

    fun loadSpeedPref(mangaId: Long = -1L, prefStore: PreferenceStore = Injekt.get()) {
        activeMangaId = mangaId
        val globalSpeed = prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.5f).get().coerceIn(0.4f, 6.0f)
        val perManga = TakimiScanEnhancer.getAutoScrollSpeedForManga(mangaId, globalSpeed)
        _autoScrollSpeed.value = perManga.coerceIn(0.4f, 6.0f)
    }

    fun recordOcrHistory(result: OcrTranslationResult) {
        val current = _ocrHistory.value.filterNot { it.originalText == result.originalText && it.lang == result.lang }
        _ocrHistory.value = (listOf(result) + current).take(15)
    }

    fun openDialog() {
        _dialogOpen.value = true
    }

    fun closeDialog() {
        _dialogOpen.value = false
    }

    fun startAutoScroll(mangaId: Long = activeMangaId, prefStore: PreferenceStore = Injekt.get()) {
        loadSpeedPref(mangaId, prefStore)
        _autoScrollActive.value = true
        _autoScrollPausedByButton.value = false
        _dialogOpen.value = false
    }

    fun stopAutoScroll() {
        _autoScrollActive.value = false
        _autoScrollPausedByButton.value = false
    }

    fun toggleAutoScrollPause() {
        _autoScrollPausedByButton.value = !_autoScrollPausedByButton.value
    }

    fun adjustAutoScrollSpeed(delta: Float, prefStore: PreferenceStore = Injekt.get()) {
        val next = ((_autoScrollSpeed.value + delta) * 10f).roundToInt() / 10f
        setAutoScrollSpeed(next, prefStore)
    }

    fun setAutoScrollSpeed(value: Float, prefStore: PreferenceStore = Injekt.get()) {
        val clamped = ((value * 10f).roundToInt() / 10f).coerceIn(0.4f, 6.0f)
        _autoScrollSpeed.value = clamped
        prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.5f).set(clamped)
        if (activeMangaId > 0L) {
            TakimiScanEnhancer.setAutoScrollSpeedForManga(activeMangaId, clamped, prefStore)
        }
    }

    fun onUserTouchDown() {
        if (_autoScrollActive.value) {
            fingerDown = true
        }
    }

    fun onUserTouchUp() {
        if (fingerDown) {
            fingerDown = false
            touchResumeAtMillis = System.currentTimeMillis() + 750L
        }
    }

    fun isTouchPausedNow(): Boolean {
        return fingerDown || _autoScrollPausedByButton.value || System.currentTimeMillis() < touchResumeAtMillis
    }

    fun openOcrMode() {
        _autoScrollActive.value = false
        _dialogOpen.value = false
        _ocrActive.value = true
    }

    fun closeOcrMode() {
        _ocrActive.value = false
    }

    fun startMinutes(minutes: Int) {
        _mode.value = SleepTimerMode.MINUTES
        _remainingSeconds.value = minutes * 60
        _expiredDialogOpen.value = false
        _dialogOpen.value = false
    }

    fun startEndOfChapter() {
        _mode.value = SleepTimerMode.END_OF_CHAPTER
        _remainingSeconds.value = 0
        _expiredDialogOpen.value = false
        _dialogOpen.value = false
    }

    fun cancel() {
        _mode.value = SleepTimerMode.OFF
        _remainingSeconds.value = 0
        _expiredDialogOpen.value = false
        _autoScrollActive.value = false
        _autoScrollPausedByButton.value = false
        _ocrActive.value = false
        fingerDown = false
    }

    fun tickOneSecond(): Boolean {
        if (_mode.value != SleepTimerMode.MINUTES) return false
        val next = (_remainingSeconds.value - 1).coerceAtLeast(0)
        _remainingSeconds.value = next
        if (next == 0) {
            _mode.value = SleepTimerMode.OFF
            _expiredDialogOpen.value = true
            return true
        }
        return false
    }

    fun triggerEndOfChapter() {
        if (_mode.value == SleepTimerMode.END_OF_CHAPTER) {
            _mode.value = SleepTimerMode.OFF
            _expiredDialogOpen.value = true
        }
    }

    fun dismissExpired() {
        _expiredDialogOpen.value = false
    }

    fun formatCompactLabel(mode: SleepTimerMode, remainingSec: Int): String? {
        return when (mode) {
            SleepTimerMode.OFF -> null
            SleepTimerMode.END_OF_CHAPTER -> "до конца гл."
            SleepTimerMode.MINUTES -> {
                val mins = remainingSec / 60
                val secs = remainingSec % 60
                "%d:%02d".format(mins, secs)
            }
        }
    }

    fun isHourInNightRange(hour: Int, startHour: Int, endHour: Int): Boolean {
        return if (startHour == endHour) {
            true
        } else if (startHour < endHour) {
            hour in startHour until endHour
        } else {
            hour >= startHour || hour < endHour
        }
    }
}

private suspend fun captureWindowRect(window: Window, rect: Rect): Bitmap {
    val w = rect.width().coerceAtLeast(1)
    val h = rect.height().coerceAtLeast(1)
    return try {
        suspendCancellableCoroutine { cont ->
            val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            PixelCopy.request(
                window,
                rect,
                bitmap,
                { result ->
                    if (result == PixelCopy.SUCCESS) {
                        if (cont.isActive) cont.resume(bitmap) else bitmap.recycle()
                    } else {
                        bitmap.recycle()
                        if (cont.isActive) cont.resumeWithException(RuntimeException("PixelCopy code=$result"))
                    }
                },
                Handler(Looper.getMainLooper()),
            )
        }
    } catch (_: Throwable) {
        val decor = window.decorView
        val full = Bitmap.createBitmap(decor.width.coerceAtLeast(1), decor.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(full)
        decor.draw(canvas)
        val safeLeft = rect.left.coerceIn(0, (full.width - 1).coerceAtLeast(0))
        val safeTop = rect.top.coerceIn(0, (full.height - 1).coerceAtLeast(0))
        val safeW = w.coerceAtMost((full.width - safeLeft).coerceAtLeast(1))
        val safeH = h.coerceAtMost((full.height - safeTop).coerceAtLeast(1))
        val cropped = Bitmap.createBitmap(full, safeLeft, safeTop, safeW, safeH)
        if (cropped !== full) full.recycle()
        cropped
    }
}

private suspend fun savePanelBitmapToGallery(context: Context, bitmap: Bitmap): Uri? = withContext(Dispatchers.IO) {
    val fileName = "TakimiSU_${System.currentTimeMillis()}.png"
    val resolver = context.contentResolver
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, fileName)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/TakimiSU")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@withContext null
        try {
            resolver.openOutputStream(uri)?.use { stream ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)
            }
            val done = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    } else {
        @Suppress("DEPRECATION")
        val path = MediaStore.Images.Media.insertImage(resolver, bitmap, fileName, "TakimiSU panel")
        path?.let { Uri.parse(it) }
    }
}

@Composable
fun BoxScope.TakimiReaderOverlay(
    mangaId: Long = -1L,
    window: Window,
    viewer: Viewer?,
    menuVisible: Boolean,
    showPageNumber: Boolean,
    currentPageText: String,
    totalPages: Int,
    currentChapterId: Long?,
    onShowMenu: () -> Unit,
    onHideMenu: () -> Unit,
    onExitReader: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val showEtaPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_ETA_PREF_KEY, true) }
    val nightEnabledPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_ENABLED_PREF_KEY, false) }
    val nightStartPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_START_HOUR_PREF_KEY, 23) }
    val nightEndPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_END_HOUR_PREF_KEY, 7) }
    val nightAlphaPref = remember { prefStore.getFloat(TakimiReaderSession.NIGHT_ALPHA_PREF_KEY, 0.25f) }
    val nightWarmPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_WARM_PREF_KEY, true) }
    val ocrLangPref = remember { prefStore.getString(TakimiOcrEngine.OCR_LANG_PREF_KEY, OcrSourceLang.EN.code) }

    val gapTrimPref = remember { prefStore.getBoolean(TakimiScanEnhancer.GAP_TRIM_PREF_KEY, false) }
    val seamTrimPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SEAM_TRIM_PREF_KEY, false) }
    val smartAmoledPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SMART_AMOLED_BW_PREF_KEY, false) }
    val sharpenPref = remember { prefStore.getBoolean(TakimiScanEnhancer.SHARPEN_PREF_KEY, false) }
    val floatingOcrPref = remember { prefStore.getBoolean(TakimiScanEnhancer.FLOATING_OCR_BTN_PREF_KEY, false) }
    val chapterBarPref = remember { prefStore.getBoolean(TakimiScanEnhancer.CHAPTER_PROGRESS_BAR_PREF_KEY, false) }

    val showEta by showEtaPref.changes().collectAsState(initial = showEtaPref.get())
    val nightEnabled by nightEnabledPref.changes().collectAsState(initial = nightEnabledPref.get())
    val nightStart by nightStartPref.changes().collectAsState(initial = nightStartPref.get())
    val nightEnd by nightEndPref.changes().collectAsState(initial = nightEndPref.get())
    val nightAlpha by nightAlphaPref.changes().collectAsState(initial = nightAlphaPref.get())
    val nightWarm by nightWarmPref.changes().collectAsState(initial = nightWarmPref.get())
    val ocrLangCode by ocrLangPref.changes().collectAsState(initial = ocrLangPref.get())

    val gapTrim by gapTrimPref.changes().collectAsState(initial = gapTrimPref.get())
    val seamTrim by seamTrimPref.changes().collectAsState(initial = seamTrimPref.get())
    val smartAmoled by smartAmoledPref.changes().collectAsState(initial = smartAmoledPref.get())
    val sharpen by sharpenPref.changes().collectAsState(initial = sharpenPref.get())
    val floatingOcrEnabled by floatingOcrPref.changes().collectAsState(initial = floatingOcrPref.get())
    val chapterBarEnabled by chapterBarPref.changes().collectAsState(initial = chapterBarPref.get())

    val activeScanPreset by TakimiScanEnhancer.activeGpuPreset.collectAsState()
    val dialogOpen by TakimiReaderSession.dialogOpen.collectAsState()
    val timerMode by TakimiReaderSession.mode.collectAsState()
    val remainingSec by TakimiReaderSession.remainingSeconds.collectAsState()
    val expiredOpen by TakimiReaderSession.expiredDialogOpen.collectAsState()
    val autoScrollActive by TakimiReaderSession.autoScrollActive.collectAsState()
    val autoScrollPaused by TakimiReaderSession.autoScrollPausedByButton.collectAsState()
    val autoScrollSpeed by TakimiReaderSession.autoScrollSpeed.collectAsState()
    val ocrActive by TakimiReaderSession.ocrActive.collectAsState()
    val ocrHistory by TakimiReaderSession.ocrHistory.collectAsState()

    var currentHour by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }

    LaunchedEffect(mangaId) {
        if (mangaId > 0L) {
            TakimiScanEnhancer.setCurrentManga(mangaId, prefStore)
            TakimiReaderSession.loadSpeedPref(mangaId, prefStore)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            TakimiReaderSession.cancel()
            TakimiReaderSession.closeDialog()
            TakimiScanEnhancer.clearCurrentManga()
        }
    }

    LaunchedEffect(nightEnabled) {
        if (nightEnabled) {
            while (isActive) {
                currentHour = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
                delay(60_000L)
            }
        }
    }

    LaunchedEffect(ocrActive) {
        if (ocrActive && menuVisible) {
            onHideMenu()
        }
    }

    val isNightFilterActive = nightEnabled && TakimiReaderSession.isHourInNightRange(currentHour, nightStart, nightEnd)
    if (isNightFilterActive && !ocrActive) {
        val baseColor = if (nightWarm) Color(0xFFFF8C24) else Color.Black
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(baseColor.copy(alpha = nightAlpha.coerceIn(0.05f, 0.65f))),
        )
    }

    LaunchedEffect(autoScrollActive, menuVisible, ocrActive, viewer) {
        if (!autoScrollActive || menuVisible || ocrActive) return@LaunchedEffect
        val webtoonViewer = viewer as? WebtoonViewer
        if (webtoonViewer != null) {
            val basePxPerSec = with(density) { 48.dp.toPx() }
            var lastNanos = 0L
            var fractionalPx = 0f
            while (isActive) {
                withFrameNanos { frameNanos ->
                    if (lastNanos != 0L && !TakimiReaderSession.isTouchPausedNow()) {
                        val dtSec = ((frameNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.05f)
                        val speedPxPerSec = basePxPerSec * TakimiReaderSession.autoScrollSpeed.value
                        fractionalPx += speedPxPerSec * dtSec
                        val wholePx = fractionalPx.toInt()
                        if (wholePx >= 1) {
                            fractionalPx -= wholePx
                            webtoonViewer.recycler.scrollBy(0, wholePx)
                        }
                    }
                    lastNanos = frameNanos
                }
            }
        } else if (viewer != null) {
            while (isActive) {
                val delayMs = (6000L / TakimiReaderSession.autoScrollSpeed.value).toLong().coerceIn(1200L, 15000L)
                delay(delayMs)
                if (!TakimiReaderSession.isTouchPausedNow()) {
                    (viewer as? PagerViewer)?.moveToNext()
                }
            }
        }
    }

    LaunchedEffect(timerMode) {
        if (timerMode == SleepTimerMode.MINUTES) {
            while (TakimiReaderSession.mode.value == SleepTimerMode.MINUTES) {
                delay(1_000L)
                val expired = TakimiReaderSession.tickOneSecond()
                if (expired) {
                    TakimiReaderSession.stopAutoScroll()
                    onShowMenu()
                    break
                }
            }
        }
    }

    var lastChapterId by remember { mutableStateOf<Long?>(null) }
    var lastPageNum by remember { mutableIntStateOf(1) }
    var lastPageTimestamp by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var avgSecPerPage by remember { mutableDoubleStateOf(8.0) }

    val parsedPage = remember(currentPageText) {
        currentPageText.takeWhile { it.isDigit() }.toIntOrNull() ?: 1
    }

    LaunchedEffect(currentChapterId) {
        if (currentChapterId != null && lastChapterId != null && currentChapterId != lastChapterId) {
            if (TakimiReaderSession.mode.value == SleepTimerMode.END_OF_CHAPTER) {
                TakimiReaderSession.triggerEndOfChapter()
                TakimiReaderSession.stopAutoScroll()
                onShowMenu()
            }
        }
        if (currentChapterId != null) {
            lastChapterId = currentChapterId
            lastPageNum = parsedPage
            lastPageTimestamp = System.currentTimeMillis()
        }
    }

    LaunchedEffect(parsedPage, currentChapterId) {
        val now = System.currentTimeMillis()
        val pageDelta = (parsedPage - lastPageNum).let { if (it > 0) it else 0 }
        if (pageDelta in 1..4) {
            val elapsedSec = (now - lastPageTimestamp) / 1000.0
            val secPerPage = elapsedSec / pageDelta.toDouble()
            if (secPerPage in 1.5..45.0) {
                avgSecPerPage = avgSecPerPage * 0.72 + secPerPage * 0.28
            }
        }
        lastPageNum = parsedPage
        lastPageTimestamp = now
    }

    if (chapterBarEnabled && !menuVisible && !ocrActive && totalPages > 1) {
        val progress = (parsedPage.toFloat() / totalPages.toFloat()).coerceIn(0f, 1f)
        val barColor = MaterialTheme.colorScheme.primary
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(2.dp)
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .drawBehind {
                    drawRect(color = Color.Black.copy(alpha = 0.28f))
                    drawRect(
                        color = barColor.copy(alpha = 0.85f),
                        topLeft = Offset.Zero,
                        size = Size(size.width * progress, size.height),
                    )
                },
        )
    }

    if (floatingOcrEnabled && !menuVisible && !ocrActive) {
        var fabOffsetY by remember { mutableFloatStateOf(0f) }
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .offset { IntOffset(0, fabOffsetY.roundToInt()) }
                .padding(end = 8.dp)
                .size(40.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.48f))
                .pointerInput(Unit) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        fabOffsetY = (fabOffsetY + dragAmount.y).coerceIn(-450f, 450f)
                    }
                }
                .clickable { TakimiReaderSession.openOcrMode() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.Translate,
                contentDescription = "OCR",
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(20.dp),
            )
        }
    }

    val etaLabel = remember(showEta, parsedPage, totalPages, avgSecPerPage) {
        if (!showEta || totalPages <= 1) return@remember null
        val remPages = (totalPages - parsedPage).coerceAtLeast(0)
        if (remPages == 0) return@remember null
        val etaSec = (remPages * avgSecPerPage).toInt()
        if (etaSec < 50) "<1 мин" else "~${ceil(etaSec / 60.0).toInt()} мин"
    }

    val timerLabel = TakimiReaderSession.formatCompactLabel(timerMode, remainingSec)

    if (!menuVisible && !ocrActive && (timerLabel != null || (showPageNumber && etaLabel != null))) {
        val pillText = buildList {
            if (showPageNumber && etaLabel != null) add(etaLabel)
            if (timerLabel != null) add("⏱ $timerLabel")
        }.joinToString(" • ")

        if (pillText.isNotEmpty()) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.Black.copy(alpha = 0.55f))
                    .clickable { TakimiReaderSession.openDialog() }
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = pillText,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.92f),
                )
            }
        }
    }

    if (autoScrollActive && !menuVisible && !ocrActive) {
        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 10.dp, bottom = 8.dp)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = 0.65f))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { TakimiReaderSession.adjustAutoScrollSpeed(-0.3f, prefStore) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Outlined.Remove, contentDescription = "Медленнее", tint = Color.White, modifier = Modifier.size(16.dp))
            }
            Text(
                text = "%.1fx".format(autoScrollSpeed),
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            IconButton(
                onClick = { TakimiReaderSession.adjustAutoScrollSpeed(0.3f, prefStore) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Outlined.Add, contentDescription = "Быстрее", tint = Color.White, modifier = Modifier.size(16.dp))
            }
            IconButton(
                onClick = { TakimiReaderSession.toggleAutoScrollPause() },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(
                    imageVector = if (autoScrollPaused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                    contentDescription = "Пауза",
                    tint = Color.White,
                    modifier = Modifier.size(16.dp),
                )
            }
            IconButton(
                onClick = { TakimiReaderSession.stopAutoScroll() },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Outlined.Close, contentDescription = "Стоп", tint = Color.White, modifier = Modifier.size(16.dp))
            }
        }
    }

    if (ocrActive) {
        val currentOcrLang = OcrSourceLang.entries.firstOrNull { it.code == ocrLangCode } ?: OcrSourceLang.EN
        var overlayMode by remember { mutableStateOf(CaptureOverlayMode.OCR) }
        var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
        var dragStart by remember { mutableStateOf<Offset?>(null) }
        var dragEnd by remember { mutableStateOf<Offset?>(null) }
        var isCapturing by remember { mutableStateOf(false) }
        var isProcessing by remember { mutableStateOf(false) }
        var ocrResult by remember { mutableStateOf<OcrTranslationResult?>(null) }
        var ocrError by remember { mutableStateOf<String?>(null) }
        var lastCapturedBitmap by remember { mutableStateOf<Bitmap?>(null) }
        var showHistoryDialog by remember { mutableStateOf(false) }

        DisposableEffect(Unit) {
            onDispose {
                lastCapturedBitmap?.recycle()
                lastCapturedBitmap = null
            }
        }

        fun runOcrOnBitmap(bitmap: Bitmap, lang: OcrSourceLang) {
            scope.launch {
                isProcessing = true
                ocrError = null
                try {
                    val res = TakimiOcrEngine.recognizeAndTranslate(bitmap, lang)
                    ocrResult = res
                    TakimiReaderSession.recordOcrHistory(res)
                } catch (err: Throwable) {
                    ocrError = err.message ?: "Ошибка распознавания"
                } finally {
                    isProcessing = false
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords -> overlayOrigin = coords.positionInWindow() }
                .pointerInput(currentOcrLang, overlayMode, isProcessing) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (isProcessing) return@detectDragGestures
                            ocrResult = null
                            ocrError = null
                            lastCapturedBitmap?.recycle()
                            lastCapturedBitmap = null
                            dragStart = offset
                            dragEnd = offset
                        },
                        onDrag = { change, _ ->
                            if (isProcessing) return@detectDragGestures
                            change.consume()
                            dragEnd = change.position
                        },
                        onDragCancel = {
                            dragStart = null
                            dragEnd = null
                        },
                        onDragEnd = {
                            val s = dragStart
                            val e = dragEnd
                            if (s == null || e == null || isProcessing) {
                                dragStart = null
                                dragEnd = null
                                return@detectDragGestures
                            }
                            val left = (min(s.x, e.x) + overlayOrigin.x).roundToInt()
                            val top = (min(s.y, e.y) + overlayOrigin.y).roundToInt()
                            val right = (max(s.x, e.x) + overlayOrigin.x).roundToInt()
                            val bottom = (max(s.y, e.y) + overlayOrigin.y).roundToInt()

                            val decorW = window.decorView.width
                            val decorH = window.decorView.height
                            val cropRect = Rect(
                                left.coerceIn(0, (decorW - 1).coerceAtLeast(0)),
                                top.coerceIn(0, (decorH - 1).coerceAtLeast(0)),
                                right.coerceIn(1, decorW.coerceAtLeast(1)),
                                bottom.coerceIn(1, decorH.coerceAtLeast(1)),
                            )
                            if (cropRect.width() < 24 || cropRect.height() < 24) {
                                dragStart = null
                                dragEnd = null
                                return@detectDragGestures
                            }

                            scope.launch {
                                isCapturing = true
                                isProcessing = true
                                ocrError = null
                                ocrResult = null
                                withFrameNanos { }
                                withFrameNanos { }
                                val bitmap = runCatching { captureWindowRect(window, cropRect) }.getOrElse { err ->
                                    isCapturing = false
                                    isProcessing = false
                                    ocrError = "Ошибка захвата: ${err.message}"
                                    return@launch
                                }
                                isCapturing = false
                                dragStart = null
                                dragEnd = null
                                lastCapturedBitmap?.recycle()
                                lastCapturedBitmap = bitmap

                                if (overlayMode == CaptureOverlayMode.OCR) {
                                    runOcrOnBitmap(bitmap, currentOcrLang)
                                } else {
                                    isProcessing = false
                                }
                            }
                        },
                    )
                },
        ) {
            if (!isCapturing) {
                val borderColor = MaterialTheme.colorScheme.primary
                Canvas(modifier = Modifier.fillMaxSize()) {
                    drawRect(color = Color.Black.copy(alpha = 0.22f))
                    val s = dragStart
                    val e = dragEnd
                    if (s != null && e != null) {
                        val tl = Offset(min(s.x, e.x), min(s.y, e.y))
                        val sz = Size(kotlin.math.abs(e.x - s.x), kotlin.math.abs(e.y - s.y))
                        drawRect(color = borderColor.copy(alpha = 0.14f), topLeft = tl, size = sz)
                        drawRect(color = borderColor, topLeft = tl, size = sz, style = Stroke(width = 3.dp.toPx()))
                    }
                }

                ElevatedCard(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        FilterChip(
                            selected = overlayMode == CaptureOverlayMode.OCR,
                            onClick = {
                                overlayMode = CaptureOverlayMode.OCR
                                ocrResult = null
                                ocrError = null
                            },
                            label = { Text("OCR") },
                        )
                        FilterChip(
                            selected = overlayMode == CaptureOverlayMode.CROP_PANEL,
                            onClick = {
                                overlayMode = CaptureOverlayMode.CROP_PANEL
                                ocrResult = null
                                ocrError = null
                            },
                            leadingIcon = { Icon(Icons.Outlined.Crop, contentDescription = null, modifier = Modifier.size(16.dp)) },
                            label = { Text("Кадр") },
                        )
                        if (overlayMode == CaptureOverlayMode.OCR) {
                            OcrSourceLang.entries.forEach { lang ->
                                FilterChip(
                                    selected = currentOcrLang == lang,
                                    onClick = {
                                        ocrLangPref.set(lang.code)
                                        val bmp = lastCapturedBitmap
                                        if (bmp != null && !bmp.isRecycled && !isProcessing) {
                                            runOcrOnBitmap(bmp, lang)
                                        }
                                    },
                                    label = { Text(lang.label) },
                                )
                            }
                            if (ocrHistory.isNotEmpty()) {
                                IconButton(
                                    onClick = { showHistoryDialog = true },
                                    modifier = Modifier.size(32.dp),
                                ) {
                                    Icon(Icons.Outlined.History, contentDescription = "История OCR")
                                }
                            }
                        }
                        IconButton(
                            onClick = { TakimiReaderSession.closeOcrMode() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Закрыть")
                        }
                    }
                }

                if (dragStart == null && ocrResult == null && ocrError == null && !isProcessing && (overlayMode == CaptureOverlayMode.OCR || lastCapturedBitmap == null)) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(Color.Black.copy(alpha = 0.72f))
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                    ) {
                        Text(
                            text = if (overlayMode == CaptureOverlayMode.OCR) {
                                "Обведи бабл пальцем (${currentOcrLang.label} → RU)"
                            } else {
                                "Обведи нужный кадр или арт для сохранения"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Color.White,
                        )
                    }
                }

                if (isProcessing) {
                    ElevatedCard(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(16.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            Text("Распознаю и перевожу (${currentOcrLang.label} → RU)...")
                        }
                    }
                }

                if (ocrError != null && !isProcessing) {
                    ElevatedCard(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(16.dp)
                            .fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = ocrError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                            val retryBmp = lastCapturedBitmap
                            if (retryBmp != null && !retryBmp.isRecycled) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text("Другой язык:", style = MaterialTheme.typography.labelSmall)
                                    OcrSourceLang.entries.forEach { lang ->
                                        TextButton(
                                            onClick = {
                                                ocrLangPref.set(lang.code)
                                                runOcrOnBitmap(retryBmp, lang)
                                            },
                                        ) {
                                            Text(lang.label)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                val res = ocrResult
                if (overlayMode == CaptureOverlayMode.OCR && res != null && !isProcessing) {
                    ElevatedCard(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(14.dp)
                            .fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "Перевод (${res.lang.label} → RU)",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                val retryBmp = lastCapturedBitmap
                                if (retryBmp != null && !retryBmp.isRecycled) {
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        OcrSourceLang.entries.filter { it != res.lang }.forEach { otherLang ->
                                            TextButton(
                                                onClick = {
                                                    ocrLangPref.set(otherLang.code)
                                                    runOcrOnBitmap(retryBmp, otherLang)
                                                },
                                            ) {
                                                Text("Как ${otherLang.label}", style = MaterialTheme.typography.labelSmall)
                                            }
                                        }
                                    }
                                }
                            }
                            Text(
                                text = res.translatedText,
                                style = MaterialTheme.typography.bodyLarge,
                                fontWeight = FontWeight.Medium,
                            )
                            HorizontalDivider()
                            Text(
                                text = res.originalText,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 4,
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("OCR", "${res.translatedText}\n(${res.originalText})"))
                                        context.toast("Скопировано")
                                    },
                                ) {
                                    Icon(Icons.Outlined.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Копировать")
                                }
                                TextButton(onClick = { ocrResult = null }) {
                                    Text("Ещё бабл")
                                }
                                TextButton(onClick = { TakimiReaderSession.closeOcrMode() }) {
                                    Text("Готово")
                                }
                            }
                        }
                    }
                }

                val panelBmp = lastCapturedBitmap
                if (overlayMode == CaptureOverlayMode.CROP_PANEL && panelBmp != null && !panelBmp.isRecycled && !isProcessing) {
                    val imgBmp = remember(panelBmp) { panelBmp.asImageBitmap() }
                    ElevatedCard(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .navigationBarsPadding()
                            .padding(14.dp)
                            .fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Image(
                                bitmap = imgBmp,
                                contentDescription = "Вырезанный кадр",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .clip(RoundedCornerShape(8.dp)),
                            )
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(
                                    onClick = {
                                        lastCapturedBitmap?.recycle()
                                        lastCapturedBitmap = null
                                    },
                                ) {
                                    Text("Заново")
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val uri = savePanelBitmapToGallery(context, panelBmp)
                                            if (uri != null) {
                                                context.toast("Сохранено в Pictures/TakimiSU")
                                                TakimiReaderSession.closeOcrMode()
                                            } else {
                                                context.toast("Не удалось сохранить кадр")
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Сохранить")
                                }
                                TextButton(
                                    onClick = {
                                        scope.launch {
                                            val uri = savePanelBitmapToGallery(context, panelBmp)
                                            if (uri != null) {
                                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                    type = "image/png"
                                                    putExtra(Intent.EXTRA_STREAM, uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(shareIntent, "Поделиться кадром"))
                                                TakimiReaderSession.closeOcrMode()
                                            } else {
                                                context.toast("Не удалось подготовить кадр")
                                            }
                                        }
                                    },
                                ) {
                                    Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" Поделиться")
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showHistoryDialog) {
            AlertDialog(
                onDismissRequest = { showHistoryDialog = false },
                title = { Text("История переводов OCR") },
                text = {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ocrHistory.forEach { item ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                        cm.setPrimaryClip(ClipData.newPlainText("OCR", item.translatedText))
                                        context.toast("Скопировано")
                                    },
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = "[${item.lang.label}] ${item.translatedText}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                )
                                Text(
                                    text = item.originalText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2,
                                )
                                HorizontalDivider()
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showHistoryDialog = false }) {
                        Text("Закрыть")
                    }
                },
            )
        }
    }

    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = { TakimiReaderSession.closeDialog() },
            title = { Text("Инструменты читалки (TakimiSU)") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 460.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Улучшение сканов для тайтла (GPU)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ScanGpuPreset.entries.forEach { preset ->
                            FilterChip(
                                selected = activeScanPreset == preset,
                                onClick = { TakimiScanEnhancer.setPresetForManga(mangaId, preset, prefStore) },
                                label = { Text(preset.label) },
                            )
                        }
                    }

                    Text(
                        text = "Обработка сканов и вебтунов (при загрузке)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Сжимать пустые полосы вебтуна", style = MaterialTheme.typography.bodyMedium)
                            Text("Убирает длинные белые/чёрные пустоты между фреймами", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(checked = gapTrim, onCheckedChange = { gapTrimPref.set(it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Умный AMOLED для ч/б (цвет не трогает)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = smartAmoled, onCheckedChange = { smartAmoledPref.set(it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Срез швов вебтуна (1–3 px)", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = seamTrim, onCheckedChange = { seamTrimPref.set(it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Резкость мыльных сканов", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = sharpen, onCheckedChange = { sharpenPref.set(it) })
                    }

                    HorizontalDivider()

                    Text(
                        text = "Плавный автоскролл (пауза при касании)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Скорость тайтла: %.1fx".format(autoScrollSpeed), style = MaterialTheme.typography.bodyMedium)
                        TextButton(
                            onClick = {
                                if (autoScrollActive) {
                                    TakimiReaderSession.stopAutoScroll()
                                } else {
                                    TakimiReaderSession.startAutoScroll(mangaId, prefStore)
                                    onHideMenu()
                                }
                            },
                        ) {
                            Text(if (autoScrollActive) "Остановить" else "Запустить")
                        }
                    }
                    Slider(
                        value = autoScrollSpeed,
                        onValueChange = { TakimiReaderSession.setAutoScrollSpeed(it, prefStore) },
                        valueRange = 0.4f..6.0f,
                    )

                    HorizontalDivider()

                    Text(
                        text = "Удобство чтения",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Плавающая кнопка OCR сбоку", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = floatingOcrEnabled, onCheckedChange = { floatingOcrPref.set(it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Микро-полоска прогресса главы", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = chapterBarEnabled, onCheckedChange = { chapterBarPref.set(it) })
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Показывать ETA главы", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        Switch(checked = showEta, onCheckedChange = { showEtaPref.set(it) })
                    }

                    HorizontalDivider()

                    Text(
                        text = "Таймер сна",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (timerLabel != null) {
                        Text(
                            text = "Активен таймер: $timerLabel",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        listOf(15, 30, 45, 60).forEach { mins ->
                            FilterChip(
                                selected = timerMode == SleepTimerMode.MINUTES && remainingSec in ((mins - 1) * 60 + 1)..(mins * 60),
                                onClick = { TakimiReaderSession.startMinutes(mins) },
                                label = { Text("${mins}м") },
                            )
                        }
                    }
                    FilterChip(
                        selected = timerMode == SleepTimerMode.END_OF_CHAPTER,
                        onClick = { TakimiReaderSession.startEndOfChapter() },
                        label = { Text("До конца текущей главы") },
                    )

                    HorizontalDivider()

                    Text(
                        text = "Ночной фильтр по часам",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Включать автоматически", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = nightEnabled, onCheckedChange = { nightEnabledPref.set(it) })
                    }
                    if (nightEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("С ", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { nightStartPref.set((nightStart + 23) % 24) }) { Text("−") }
                                Text("%02d:00".format(nightStart), style = MaterialTheme.typography.labelLarge)
                                TextButton(onClick = { nightStartPref.set((nightStart + 1) % 24) }) { Text("+") }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text("До ", style = MaterialTheme.typography.bodySmall)
                                TextButton(onClick = { nightEndPref.set((nightEnd + 23) % 24) }) { Text("−") }
                                Text("%02d:00".format(nightEnd), style = MaterialTheme.typography.labelLarge)
                                TextButton(onClick = { nightEndPref.set((nightEnd + 1) % 24) }) { Text("+") }
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = nightWarm,
                                onClick = { nightWarmPref.set(true) },
                                label = { Text("Тёплый оттенок") },
                            )
                            FilterChip(
                                selected = !nightWarm,
                                onClick = { nightWarmPref.set(false) },
                                label = { Text("Тёмный") },
                            )
                        }
                        Text("Сила фильтра: ${(nightAlpha * 100).roundToInt()}%", style = MaterialTheme.typography.bodySmall)
                        Slider(
                            value = nightAlpha,
                            onValueChange = { nightAlphaPref.set(it.coerceIn(0.08f, 0.65f)) },
                            valueRange = 0.08f..0.65f,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { TakimiReaderSession.closeDialog() }) {
                    Text("Закрыть")
                }
            },
            dismissButton = {
                if (timerMode != SleepTimerMode.OFF) {
                    TextButton(onClick = {
                        TakimiReaderSession.cancel()
                        TakimiReaderSession.closeDialog()
                    }) {
                        Text("Сбросить таймер")
                    }
                }
            },
        )
    }

    if (expiredOpen) {
        AlertDialog(
            onDismissRequest = { TakimiReaderSession.dismissExpired() },
            title = { Text("Время отдыхать") },
            text = { Text("Таймер сна в читалке сработал. Продолжить чтение ещё 10 минут или закрыть читалку?") },
            confirmButton = {
                TextButton(onClick = {
                    TakimiReaderSession.dismissExpired()
                    onExitReader()
                }) {
                    Text("Закрыть читалку")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { TakimiReaderSession.startMinutes(10) }) {
                        Text("+10 мин")
                    }
                    TextButton(onClick = { TakimiReaderSession.dismissExpired() }) {
                        Text("Остаться")
                    }
                }
            },
        )
    }
}
