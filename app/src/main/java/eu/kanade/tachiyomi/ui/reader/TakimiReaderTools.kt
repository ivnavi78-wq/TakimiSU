package eu.kanade.tachiyomi.ui.reader

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Window
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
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

    @Volatile
    private var fingerDown = false

    @Volatile
    private var touchResumeAtMillis = 0L

    fun loadSpeedPref(prefStore: PreferenceStore = Injekt.get()) {
        _autoScrollSpeed.value = prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.5f).get().coerceIn(0.4f, 6.0f)
    }

    fun openDialog() {
        _dialogOpen.value = true
    }

    fun closeDialog() {
        _dialogOpen.value = false
    }

    fun startAutoScroll(prefStore: PreferenceStore = Injekt.get()) {
        loadSpeedPref(prefStore)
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
        val clamped = next.coerceIn(0.4f, 6.0f)
        _autoScrollSpeed.value = clamped
        prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.5f).set(clamped)
    }

    fun setAutoScrollSpeed(value: Float, prefStore: PreferenceStore = Injekt.get()) {
        val clamped = ((value * 10f).roundToInt() / 10f).coerceIn(0.4f, 6.0f)
        _autoScrollSpeed.value = clamped
        prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.5f).set(clamped)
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

@Composable
fun BoxScope.TakimiReaderOverlay(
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

    val showEta by showEtaPref.changes().collectAsState(initial = showEtaPref.get())
    val nightEnabled by nightEnabledPref.changes().collectAsState(initial = nightEnabledPref.get())
    val nightStart by nightStartPref.changes().collectAsState(initial = nightStartPref.get())
    val nightEnd by nightEndPref.changes().collectAsState(initial = nightEndPref.get())
    val nightAlpha by nightAlphaPref.changes().collectAsState(initial = nightAlphaPref.get())
    val nightWarm by nightWarmPref.changes().collectAsState(initial = nightWarmPref.get())
    val ocrLangCode by ocrLangPref.changes().collectAsState(initial = ocrLangPref.get())

    val dialogOpen by TakimiReaderSession.dialogOpen.collectAsState()
    val timerMode by TakimiReaderSession.mode.collectAsState()
    val remainingSec by TakimiReaderSession.remainingSeconds.collectAsState()
    val expiredOpen by TakimiReaderSession.expiredDialogOpen.collectAsState()
    val autoScrollActive by TakimiReaderSession.autoScrollActive.collectAsState()
    val autoScrollPaused by TakimiReaderSession.autoScrollPausedByButton.collectAsState()
    val autoScrollSpeed by TakimiReaderSession.autoScrollSpeed.collectAsState()
    val ocrActive by TakimiReaderSession.ocrActive.collectAsState()

    var currentHour by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }

    DisposableEffect(Unit) {
        TakimiReaderSession.loadSpeedPref(prefStore)
        onDispose {
            TakimiReaderSession.cancel()
            TakimiReaderSession.closeDialog()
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
        var overlayOrigin by remember { mutableStateOf(Offset.Zero) }
        var dragStart by remember { mutableStateOf<Offset?>(null) }
        var dragEnd by remember { mutableStateOf<Offset?>(null) }
        var isCapturing by remember { mutableStateOf(false) }
        var isProcessing by remember { mutableStateOf(false) }
        var ocrResult by remember { mutableStateOf<OcrTranslationResult?>(null) }
        var ocrError by remember { mutableStateOf<String?>(null) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { coords -> overlayOrigin = coords.positionInWindow() }
                .pointerInput(currentOcrLang, isProcessing) {
                    detectDragGestures(
                        onDragStart = { offset ->
                            if (isProcessing) return@detectDragGestures
                            ocrResult = null
                            ocrError = null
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
                                try {
                                    ocrResult = TakimiOcrEngine.recognizeAndTranslate(bitmap, currentOcrLang)
                                } catch (err: Throwable) {
                                    ocrError = err.message ?: "Ошибка распознавания"
                                } finally {
                                    bitmap.recycle()
                                    isProcessing = false
                                    dragStart = null
                                    dragEnd = null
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
                        drawRect(
                            color = borderColor.copy(alpha = 0.14f),
                            topLeft = tl,
                            size = sz,
                        )
                        drawRect(
                            color = borderColor,
                            topLeft = tl,
                            size = sz,
                            style = Stroke(width = 3.dp.toPx()),
                        )
                    }
                }

                ElevatedCard(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = "OCR:",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        OcrSourceLang.entries.forEach { lang ->
                            FilterChip(
                                selected = currentOcrLang == lang,
                                onClick = { ocrLangPref.set(lang.code) },
                                label = { Text(lang.label) },
                            )
                        }
                        IconButton(
                            onClick = { TakimiReaderSession.closeOcrMode() },
                            modifier = Modifier.size(32.dp),
                        ) {
                            Icon(Icons.Outlined.Close, contentDescription = "Закрыть OCR")
                        }
                    }
                }

                if (dragStart == null && ocrResult == null && ocrError == null && !isProcessing) {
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
                            text = "Обведи бабл пальцем (${currentOcrLang.label} → RU)",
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
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = ocrError.orEmpty(),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { ocrError = null }) {
                                Text("Ок")
                            }
                        }
                    }
                }

                val res = ocrResult
                if (res != null && !isProcessing) {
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
                            Text(
                                text = "Перевод (${res.lang.label} → RU)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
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
            }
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
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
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
                        Text("Скорость: %.1fx".format(autoScrollSpeed), style = MaterialTheme.typography.bodyMedium)
                        TextButton(
                            onClick = {
                                if (autoScrollActive) {
                                    TakimiReaderSession.stopAutoScroll()
                                } else {
                                    TakimiReaderSession.startAutoScroll(prefStore)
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
                        text = "Таймер сна и ETA",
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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text("Показывать ETA главы", style = MaterialTheme.typography.bodyMedium)
                        Switch(checked = showEta, onCheckedChange = { showEtaPref.set(it) })
                    }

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
