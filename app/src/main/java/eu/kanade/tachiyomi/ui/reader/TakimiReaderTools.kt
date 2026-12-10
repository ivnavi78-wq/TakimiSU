package eu.kanade.tachiyomi.ui.reader

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.Choreographer
import android.view.KeyEvent
import android.view.Window
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.kanade.presentation.reader.settings.ReaderControlSection
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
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
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt

enum class SleepTimerMode {
    OFF,
    MINUTES,
    END_OF_CHAPTER,
    CHAPTER_LIMIT,
}

object TakimiReaderSession {
    const val SHOW_ETA_PREF_KEY = "takimisu_reader_show_eta_v1"
    const val AUTOSCROLL_SPEED_PREF_KEY = "takimisu_reader_autoscroll_speed_v1"
    const val NIGHT_ENABLED_PREF_KEY = "takimisu_reader_night_enabled_v1"
    const val NIGHT_START_HOUR_PREF_KEY = "takimisu_reader_night_start_hour_v1"
    const val NIGHT_END_HOUR_PREF_KEY = "takimisu_reader_night_end_hour_v1"
    const val NIGHT_ALPHA_PREF_KEY = "takimisu_reader_night_alpha_v1"
    const val NIGHT_WARM_PREF_KEY = "takimisu_reader_night_warm_v1"

    const val FORCE_HIGH_HZ_PREF_KEY = "takimisu_reader_force_high_hz_v1"
    const val COMPACT_TRANSITION_PREF_KEY = "takimisu_reader_compact_transition_v1"
    const val VOL_KEYS_SPEED_PREF_KEY = "takimisu_reader_vol_keys_speed_v1"
    const val AUTOFADE_BAR_PREF_KEY = "takimisu_reader_autofade_bar_v1"
    const val SOFT_CHAPTER_STOP_PREF_KEY = "takimisu_reader_soft_chapter_stop_v1"
    const val SHOW_FPS_HUD_PREF_KEY = "takimisu_reader_show_fps_hud_v1"
    const val PRELOAD_NEXT_CHAPTER_PREF_KEY = "takimisu_reader_preload_next_chapter_v1"
    const val AUTO_RETRY_COUNT_PREF_KEY = "takimisu_reader_auto_retry_count_v1"
    const val RATE_LIMITER_ENABLED_PREF_KEY = "takimisu_rate_limiter_enabled_v1"

    const val SPEED_SLOT_1_PREF_KEY = "takimisu_autoscroll_slot_1_v1"
    const val SPEED_SLOT_2_PREF_KEY = "takimisu_autoscroll_slot_2_v1"
    const val SPEED_SLOT_3_PREF_KEY = "takimisu_autoscroll_slot_3_v1"

    private val _mode = MutableStateFlow(SleepTimerMode.OFF)
    val mode: StateFlow<SleepTimerMode> = _mode.asStateFlow()

    private val _remainingSeconds = MutableStateFlow(0)
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val _remainingChapters = MutableStateFlow(0)
    val remainingChapters: StateFlow<Int> = _remainingChapters.asStateFlow()

    private val _expiredDialogOpen = MutableStateFlow(false)
    val expiredDialogOpen: StateFlow<Boolean> = _expiredDialogOpen.asStateFlow()

    private val _autoScrollActive = MutableStateFlow(false)
    val autoScrollActive: StateFlow<Boolean> = _autoScrollActive.asStateFlow()

    private val _autoScrollPausedByButton = MutableStateFlow(false)
    val autoScrollPausedByButton: StateFlow<Boolean> = _autoScrollPausedByButton.asStateFlow()

    private val _autoScrollSpeed = MutableStateFlow(1.8f)
    val autoScrollSpeed: StateFlow<Float> = _autoScrollSpeed.asStateFlow()

    private val _lastBarInteractionMillis = MutableStateFlow(0L)
    val lastBarInteractionMillis: StateFlow<Long> = _lastBarInteractionMillis.asStateFlow()

    @Volatile
    private var activeMangaId = -1L

    @Volatile
    var activeRawMangaId: Long = -1L

    @Volatile
    var activeSessionToken: Long = 0L

    @Volatile
    var activeChapterId: Long = -1L

    @Volatile
    var activeChapterName: String = ""

    @Volatile
    var activeChapterNumber: Double = -1.0

    @Volatile
    var activePageIndex: Int = 0

    @Volatile
    var activeScanlator: String = ""

    @Volatile
    var activeTotalPages: Int = 0

    @Volatile
    var jumpToPageInCurrentChapter: ((Int) -> Unit)? = null

    @Volatile
    private var fingerDown = false

    @Volatile
    private var touchResumeAtMillis = 0L

    @Volatile
    private var preserveSessionUntilMs = 0L

    @Volatile
    private var pendingResumeAutoScroll = false

    fun markRelaunchPreserveSession(resumeAutoScroll: Boolean = false) {
        preserveSessionUntilMs = SystemClock.elapsedRealtime() + 3_500L
        pendingResumeAutoScroll = resumeAutoScroll
    }

    fun clearRelaunchPreserveSession() {
        preserveSessionUntilMs = 0L
        pendingResumeAutoScroll = false
    }

    fun shouldPreserveSessionOnDispose(): Boolean = SystemClock.elapsedRealtime() < preserveSessionUntilMs

    fun consumePendingAutoScrollResume(mangaId: Long, prefStore: PreferenceStore = Injekt.get()) {
        if (mangaId <= 0L) return
        if (!shouldPreserveSessionOnDispose()) {
            if (preserveSessionUntilMs != 0L) cancel()
            clearRelaunchPreserveSession()
            return
        }
        if (pendingResumeAutoScroll) {
            pendingResumeAutoScroll = false
            preserveSessionUntilMs = 0L
            startAutoScroll(mangaId, prefStore)
        } else if (preserveSessionUntilMs > 0L && mangaId > 0L) {
            preserveSessionUntilMs = 0L
        }
    }

    fun touchBarInteraction() {
        _lastBarInteractionMillis.value = SystemClock.elapsedRealtime()
    }

    fun getSpeedSlots(prefStore: PreferenceStore = Injekt.get()): List<Pair<String, Float>> {
        val s1 = prefStore.getFloat(SPEED_SLOT_1_PREF_KEY, 1.0f).get().coerceIn(0.4f, 6.0f)
        val s2 = prefStore.getFloat(SPEED_SLOT_2_PREF_KEY, 1.8f).get().coerceIn(0.4f, 6.0f)
        val s3 = prefStore.getFloat(SPEED_SLOT_3_PREF_KEY, 3.2f).get().coerceIn(0.4f, 6.0f)
        return listOf("Диалог" to s1, "Обычный" to s2, "Экшен" to s3)
    }

    fun cycleSpeedSlot(prefStore: PreferenceStore = Injekt.get()) {
        val slots = getSpeedSlots(prefStore).map { it.second }
        val current = _autoScrollSpeed.value
        val nearestIdx = slots.indices.minByOrNull { abs(slots[it] - current) } ?: 0
        val nextSpeed = slots[(nearestIdx + 1) % slots.size]
        setAutoScrollSpeed(nextSpeed, prefStore)
        touchBarInteraction()
    }

    fun loadSpeedPref(mangaId: Long = -1L, prefStore: PreferenceStore = Injekt.get()) {
        activeMangaId = mangaId
        val globalSpeed = prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.8f).get().coerceIn(0.4f, 6.0f)
        val perManga = TakimiScanEnhancer.getAutoScrollSpeedForManga(mangaId, globalSpeed)
        _autoScrollSpeed.value = perManga.coerceIn(0.4f, 6.0f)
    }

    fun startAutoScroll(mangaId: Long = activeMangaId, prefStore: PreferenceStore = Injekt.get()) {
        loadSpeedPref(mangaId, prefStore)
        _autoScrollEnded.value = false
        _autoScrollActive.value = true
        _autoScrollPausedByButton.value = false
        touchBarInteraction()
    }

    fun stopAutoScroll() {
        _autoScrollEnded.value = false
        _autoScrollActive.value = false
        _autoScrollPausedByButton.value = false
    }

    fun toggleAutoScrollPause() {
        _autoScrollEnded.value = false
        _autoScrollPausedByButton.value = !_autoScrollPausedByButton.value
        touchBarInteraction()
    }

    val autoScrollPausedState: StateFlow<Boolean>
        get() = _autoScrollPausedByButton

    private val _autoScrollEnded = MutableStateFlow(false)
    val autoScrollEnded: StateFlow<Boolean> = _autoScrollEnded.asStateFlow()

    fun clearAutoScrollEnded() {
        if (_autoScrollEnded.value) {
            _autoScrollEnded.value = false
        }
    }

    fun pauseAutoScroll() {
        if (_autoScrollActive.value && !_autoScrollPausedByButton.value) {
            _autoScrollEnded.value = false
            _autoScrollPausedByButton.value = true
            touchBarInteraction()
        }
    }

    fun pauseAutoScrollAtEnd() {
        if (_autoScrollActive.value && !_autoScrollPausedByButton.value) {
            _autoScrollEnded.value = true
            _autoScrollPausedByButton.value = true
            touchBarInteraction()
        }
    }

    fun adjustAutoScrollSpeed(delta: Float, prefStore: PreferenceStore = Injekt.get()) {
        val next = ((_autoScrollSpeed.value + delta) * 10f).roundToInt() / 10f
        setAutoScrollSpeed(next, prefStore)
        touchBarInteraction()
    }

    fun setAutoScrollSpeed(value: Float, prefStore: PreferenceStore = Injekt.get()) {
        val clamped = ((value * 10f).roundToInt() / 10f).coerceIn(0.4f, 6.0f)
        _autoScrollSpeed.value = clamped
        prefStore.getFloat(AUTOSCROLL_SPEED_PREF_KEY, 1.8f).set(clamped)
        if (activeMangaId > 0L) {
            TakimiScanEnhancer.setAutoScrollSpeedForManga(activeMangaId, clamped, prefStore)
        }
    }

    @Volatile
    private var volDownHoldConsumed = false

    fun handleVolumeKeyForAutoScroll(
        event: KeyEvent,
        prefStore: PreferenceStore = Injekt.get(),
    ): Boolean {
        if (!prefStore.getBoolean(VOL_KEYS_SPEED_PREF_KEY, true).get()) return false

        if (!_autoScrollActive.value) {
            if (event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) return false
            when (event.action) {
                KeyEvent.ACTION_DOWN -> {
                    if (event.repeatCount == 0) {
                        volDownHoldConsumed = false
                        return false
                    }
                    if (!volDownHoldConsumed && (event.repeatCount >= 3 || (event.eventTime - event.downTime) >= 350L)) {
                        volDownHoldConsumed = true
                        startAutoScroll(activeMangaId, prefStore)
                        return true
                    }
                    return volDownHoldConsumed
                }
                KeyEvent.ACTION_UP -> {
                    if (volDownHoldConsumed) {
                        volDownHoldConsumed = false
                        return true
                    }
                    return false
                }
                else -> return false
            }
        }

        val delta = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> 0.2f
            KeyEvent.KEYCODE_VOLUME_DOWN -> -0.2f
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_UP && volDownHoldConsumed) {
            volDownHoldConsumed = false
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (volDownHoldConsumed && event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN) {
                return true
            }
            adjustAutoScrollSpeed(delta, prefStore)
        }
        return true
    }

    fun onUserTouchDown() {
        if (_autoScrollActive.value) {
            fingerDown = true
        }
    }

    fun onUserTouchUp() {
        if (fingerDown) {
            fingerDown = false
            touchResumeAtMillis = SystemClock.elapsedRealtime() + 700L
        }
    }

    fun isTouchPausedNow(): Boolean {
        return fingerDown || _autoScrollPausedByButton.value || SystemClock.elapsedRealtime() < touchResumeAtMillis
    }

    fun startMinutes(minutes: Int) {
        _mode.value = SleepTimerMode.MINUTES
        _remainingSeconds.value = minutes * 60
        _expiredDialogOpen.value = false
    }

    fun startEndOfChapter() {
        _mode.value = SleepTimerMode.END_OF_CHAPTER
        _remainingSeconds.value = 0
        _remainingChapters.value = 1
        _expiredDialogOpen.value = false
    }

    fun startChapters(count: Int) {
        val safe = count.coerceIn(1, 20)
        _mode.value = SleepTimerMode.CHAPTER_LIMIT
        _remainingSeconds.value = 0
        _remainingChapters.value = safe
        _expiredDialogOpen.value = false
    }

    fun onChapterChangedForTimer(): Boolean {
        return when (_mode.value) {
            SleepTimerMode.END_OF_CHAPTER -> {
                _mode.value = SleepTimerMode.OFF
                _remainingChapters.value = 0
                _expiredDialogOpen.value = true
                true
            }
            SleepTimerMode.CHAPTER_LIMIT -> {
                val next = (_remainingChapters.value - 1).coerceAtLeast(0)
                _remainingChapters.value = next
                if (next == 0) {
                    _mode.value = SleepTimerMode.OFF
                    _expiredDialogOpen.value = true
                    true
                } else {
                    false
                }
            }
            else -> false
        }
    }

    fun cancelSleepTimer() {
        _mode.value = SleepTimerMode.OFF
        _remainingSeconds.value = 0
        _expiredDialogOpen.value = false
    }

    fun cancel() {
        _mode.value = SleepTimerMode.OFF
        _remainingSeconds.value = 0
        _remainingChapters.value = 0
        _expiredDialogOpen.value = false
        _autoScrollActive.value = false
        _autoScrollPausedByButton.value = false
        fingerDown = false
        touchResumeAtMillis = 0L
        clearRelaunchPreserveSession()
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

    fun formatCompactLabel(mode: SleepTimerMode, remainingSec: Int, remainingCh: Int = _remainingChapters.value): String? {
        return when (mode) {
            SleepTimerMode.OFF -> null
            SleepTimerMode.END_OF_CHAPTER -> "до конца гл."
            SleepTimerMode.CHAPTER_LIMIT -> "$remainingCh гл."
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

@OptIn(ExperimentalFoundationApi::class)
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
    currentChapterName: String = "",
    currentChapterNumber: Double = -1.0,
    currentScanlator: String = "",
    currentPageIndex: Int = 0,
    onJumpToPageIndex: (Int) -> Unit = {},
    onShowMenu: () -> Unit,
    onHideMenu: () -> Unit,
    onExitReader: () -> Unit,
    onOpenSettings: () -> Unit = {},
) {
    val density = LocalDensity.current
    val prefStore = remember { Injekt.get<PreferenceStore>() }

    val showEtaPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_ETA_PREF_KEY, true) }
    val nightEnabledPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_ENABLED_PREF_KEY, false) }
    val nightStartPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_START_HOUR_PREF_KEY, 23) }
    val nightEndPref = remember { prefStore.getInt(TakimiReaderSession.NIGHT_END_HOUR_PREF_KEY, 7) }

    LaunchedEffect(currentScanlator, totalPages) {
        TakimiReaderSession.activeScanlator = currentScanlator
        TakimiReaderSession.activeTotalPages = totalPages
    }

    val takimiAutoScrollOn by TakimiReaderSession.autoScrollActive.collectAsState()
    val takimiAutoScrollPaused by TakimiReaderSession.autoScrollPausedState.collectAsState()
    LaunchedEffect(mangaId, currentChapterId) {
        TakimiReaderSession.clearAutoScrollEnded()
    }

    LaunchedEffect(takimiAutoScrollOn, takimiAutoScrollPaused, currentChapterId) {
        if (!takimiAutoScrollOn || !takimiAutoScrollPaused) {
            TakimiReaderSession.clearAutoScrollEnded()
        }
    }
    val nightAlphaPref = remember { prefStore.getFloat(TakimiReaderSession.NIGHT_ALPHA_PREF_KEY, 0.25f) }
    val nightWarmPref = remember { prefStore.getBoolean(TakimiReaderSession.NIGHT_WARM_PREF_KEY, true) }
    val chapterBarPref = remember { prefStore.getBoolean(TakimiScanEnhancer.CHAPTER_PROGRESS_BAR_PREF_KEY, false) }
    val autoFadePref = remember { prefStore.getBoolean(TakimiReaderSession.AUTOFADE_BAR_PREF_KEY, true) }
    val showFpsPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_FPS_HUD_PREF_KEY, false) }

    val showEta by showEtaPref.changes().collectAsState(initial = showEtaPref.get())
    val nightEnabled by nightEnabledPref.changes().collectAsState(initial = nightEnabledPref.get())
    val nightStart by nightStartPref.changes().collectAsState(initial = nightStartPref.get())
    val nightEnd by nightEndPref.changes().collectAsState(initial = nightEndPref.get())
    val nightAlpha by nightAlphaPref.changes().collectAsState(initial = nightAlphaPref.get())
    val nightWarm by nightWarmPref.changes().collectAsState(initial = nightWarmPref.get())
    val chapterBarEnabled by chapterBarPref.changes().collectAsState(initial = chapterBarPref.get())
    val autoFadeEnabled by autoFadePref.changes().collectAsState(initial = autoFadePref.get())
    val showFpsHud by showFpsPref.changes().collectAsState(initial = showFpsPref.get())

    val overlayContext = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var readerResumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, _ ->
            readerResumed = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            if (!readerResumed) {
                TakimiTextCruiseControl.cancelPendingAnalysis()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val timerMode by TakimiReaderSession.mode.collectAsState()
    val remainingSec by TakimiReaderSession.remainingSeconds.collectAsState()
    val remainingCh by TakimiReaderSession.remainingChapters.collectAsState()
    val expiredOpen by TakimiReaderSession.expiredDialogOpen.collectAsState()
    val autoScrollActive by TakimiReaderSession.autoScrollActive.collectAsState()
    val autoScrollPaused by TakimiReaderSession.autoScrollPausedByButton.collectAsState()
    val autoScrollSpeed by TakimiReaderSession.autoScrollSpeed.collectAsState()
    val lastBarInteraction by TakimiReaderSession.lastBarInteractionMillis.collectAsState()

    var currentHour by remember { mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) }

    LaunchedEffect(mangaId) {
        TakimiReaderSession.activeRawMangaId = mangaId
        if (mangaId > 0L) {
            val effectiveId = TakimiChapterBridgeStore.resolvePrimaryMangaId(mangaId)
            TakimiScanEnhancer.setCurrentManga(effectiveId, prefStore)
            TakimiReaderSession.loadSpeedPref(effectiveId, prefStore)
            TakimiReaderSession.consumePendingAutoScrollResume(effectiveId, prefStore)
        }
    }

    LaunchedEffect(currentChapterId, currentChapterName, currentChapterNumber, currentPageIndex) {
        TakimiReaderSession.activeChapterId = currentChapterId ?: -1L
        TakimiReaderSession.activeChapterName = currentChapterName
        TakimiReaderSession.activeChapterNumber = currentChapterNumber
        TakimiReaderSession.activePageIndex = currentPageIndex
    }

    DisposableEffect(onJumpToPageIndex) {
        TakimiReaderSession.jumpToPageInCurrentChapter = onJumpToPageIndex
        onDispose {
            if (TakimiReaderSession.jumpToPageInCurrentChapter === onJumpToPageIndex) {
                TakimiReaderSession.jumpToPageInCurrentChapter = null
            }
        }
    }

    val sessionToken = remember { System.nanoTime() }
    DisposableEffect(sessionToken) {
        TakimiReaderSession.activeSessionToken = sessionToken
        onDispose {
            if (TakimiReaderSession.activeSessionToken == sessionToken) {
                TakimiTextCruiseControl.cancelPendingAnalysis()
                TakimiBannerFilterStore.clearRecentPageStreams()
                if (!TakimiReaderSession.shouldPreserveSessionOnDispose()) {
                    TakimiReaderSession.cancel()
                    TakimiReaderSession.clearAutoScrollEnded()
                    TakimiScanEnhancer.clearCurrentManga()
                    TakimiTextCruiseControl.resetLiveMultiplier()
                }
            }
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

    val isNightFilterActive = nightEnabled && TakimiReaderSession.isHourInNightRange(currentHour, nightStart, nightEnd)
    if (isNightFilterActive) {
        val baseColor = if (nightWarm) Color(0xFFFF8C24) else Color.Black
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(baseColor.copy(alpha = nightAlpha.coerceIn(0.05f, 0.65f))),
        )
    }

    LaunchedEffect(Unit) { TakimiTextCruiseControl.reloadFromStore(prefStore) }
    LaunchedEffect(autoScrollActive, autoScrollPaused) {
        if (!autoScrollActive || autoScrollPaused) TakimiTextCruiseControl.cancelPendingAnalysis()
    }
    val textCruiseEnabled by TakimiTextCruiseControl.enabled.collectAsState()
    val liveCruiseMultiplier by TakimiTextCruiseControl.liveMultiplier.collectAsState()

    // Native Choreographer autoscroll for WebtoonViewer (clean scrollBy without translationY jitter + Text Cruise v2)
    val basePxPerSec = with(density) { 48.dp.toPx() }
    DisposableEffect(autoScrollActive, autoScrollPaused, menuVisible, viewer, basePxPerSec, readerResumed) {
        val webtoonViewer = viewer as? WebtoonViewer
        if (!readerResumed || !autoScrollActive || autoScrollPaused || menuVisible || webtoonViewer == null) {
            TakimiTextCruiseControl.resetLiveMultiplier()
            return@DisposableEffect onDispose { }
        }

        val choreographer = Choreographer.getInstance()
        val recycler = webtoonViewer.recycler
        var running = true
        var lastNanos = 0L
        var fractionalPx = 0f
        var frameCounter = 0
        var targetCruiseMult = 1.0f
        var smoothedCruiseMult = 1.0f
        var lastUiMultPublishMs = 0L

        fun sampleDensityAtY(probeY: Float): Float {
            for (idx in 0 until recycler.childCount) {
                val child = recycler.getChildAt(idx) ?: continue
                val top = child.top.toFloat()
                val bottom = child.bottom.toFloat()
                if (probeY in top..bottom && bottom > top) {
                    val adapterPos = recycler.getChildAdapterPosition(child)
                    val page = webtoonViewer.getPageAtAdapterPosition(adapterPos) ?: return 0f
                    val chId = page.chapter.chapter.id ?: -1L
                    if (!TakimiTextCruiseControl.hasProfile(chId, page.index)) {
                        TakimiTextCruiseControl.ensureAnalyzedAsync(chId, page.index, page.stream)
                    }
                    val relY = ((probeY - top) / (bottom - top)).coerceIn(0f, 0.999f)
                    return TakimiTextCruiseControl.sampleDensity(
                        chapterId = chId,
                        pageIndex = page.index,
                        relY = relY,
                    )
                }
            }
            return 0f
        }

        val callback = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!running || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
                if (TakimiReaderSession.isTouchPausedNow()) {
                    fractionalPx = 0f
                    lastNanos = frameTimeNanos
                    choreographer.postFrameCallback(this)
                    return
                }

                if (lastNanos != 0L) {
                    val dtSec = ((frameTimeNanos - lastNanos) / 1_000_000_000f).coerceIn(0f, 0.025f)
                    frameCounter++

                    if (TakimiTextCruiseControl.isEnabled()) {
                        if (frameCounter % 6 == 0 && recycler.height > 0) {
                            val d1 = sampleDensityAtY(recycler.height * 0.42f)
                            val d2 = sampleDensityAtY(recycler.height * 0.58f)
                            val d = maxOf(d1, d2 * 0.92f)
                            targetCruiseMult = TakimiTextCruiseControl.densityToSpeedMultiplier(d)
                        }
                        val k = if (targetCruiseMult < smoothedCruiseMult) 6.5f else 3.0f
                        val blend = (1f - exp(-k * dtSec)).coerceIn(0f, 1f)
                        smoothedCruiseMult += (targetCruiseMult - smoothedCruiseMult) * blend

                        val nowMs = frameTimeNanos / 1_000_000L
                        if (nowMs - lastUiMultPublishMs >= 300L) {
                            lastUiMultPublishMs = nowMs
                            TakimiTextCruiseControl.publishLiveMultiplier(smoothedCruiseMult)
                        }
                    } else {
                        targetCruiseMult = 1.0f
                        smoothedCruiseMult = 1.0f
                    }

                    val speedPxPerSec = basePxPerSec * TakimiReaderSession.autoScrollSpeed.value * smoothedCruiseMult
                    fractionalPx += speedPxPerSec * dtSec
                    val wholePx = floor(fractionalPx).toInt()
                    if (wholePx >= 1) {
                        if (webtoonViewer.isNearEndOfItems() && !recycler.canScrollVertically(1)) {
                            fractionalPx = 0f
                            running = false
                            TakimiReaderSession.pauseAutoScrollAtEnd()
                            return
                        }
                        fractionalPx -= wholePx
                        recycler.scrollBy(0, wholePx)
                    }
                }
                lastNanos = frameTimeNanos
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(callback)

        onDispose {
            running = false
            choreographer.removeFrameCallback(callback)
            TakimiTextCruiseControl.resetLiveMultiplier()
        }
    }

    // Pager autoscroll fallback
    LaunchedEffect(autoScrollActive, autoScrollPaused, menuVisible, viewer, readerResumed) {
        val pagerViewer = viewer as? PagerViewer ?: return@LaunchedEffect
        if (!readerResumed || !autoScrollActive || autoScrollPaused || menuVisible) return@LaunchedEffect
        while (isActive) {
            val delayMs = (6000L / TakimiReaderSession.autoScrollSpeed.value).toLong().coerceIn(1200L, 15000L)
            delay(delayMs)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !TakimiReaderSession.isTouchPausedNow()) {
                pagerViewer.moveToNext()
            }
        }
    }

    // Optional Hz/FPS diagnostic HUD
    if (showFpsHud && !menuVisible && readerResumed) {
        var measuredFps by remember { mutableIntStateOf(0) }
        var displayHz by remember { mutableIntStateOf(60) }
        var maxDisplayHz by remember { mutableIntStateOf(60) }
        DisposableEffect(Unit) {
            val choreographer = Choreographer.getInstance()
            var active = true
            var frames = 0
            var windowStartNs = 0L
            val cb = object : Choreographer.FrameCallback {
                override fun doFrame(frameTimeNanos: Long) {
                    if (!active) return
                    if (windowStartNs == 0L) windowStartNs = frameTimeNanos
                    frames++
                    val elapsed = frameTimeNanos - windowStartNs
                    if (elapsed >= 500_000_000L) {
                        measuredFps = ((frames * 1_000_000_000.0) / elapsed).roundToInt()
                        val disp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            window.decorView.display
                        } else {
                            @Suppress("DEPRECATION")
                            window.windowManager?.defaultDisplay
                        }
                        displayHz = disp?.refreshRate?.roundToInt() ?: displayHz
                        maxDisplayHz = disp?.supportedModes?.maxOfOrNull { it.refreshRate }?.roundToInt() ?: displayHz
                        frames = 0
                        windowStartNs = frameTimeNanos
                    }
                    choreographer.postFrameCallback(this)
                }
            }
            choreographer.postFrameCallback(cb)
            onDispose {
                active = false
                choreographer.removeFrameCallback(cb)
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .statusBarsPadding()
                .padding(top = 6.dp, end = 10.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 7.dp, vertical = 2.dp),
        ) {
            Text(
                text = if (maxDisplayHz > displayHz) "$displayHz/${maxDisplayHz}Hz • ${measuredFps}fps" else "${displayHz}Hz • ${measuredFps}fps",
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF8CFF98),
            )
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
    var lastPageTimestamp by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var avgSecPerPage by remember { mutableDoubleStateOf(8.0) }

    val parsedPage = remember(currentPageText) {
        currentPageText.takeWhile { it.isDigit() }.toIntOrNull() ?: 1
    }

    LaunchedEffect(currentChapterId) {
        if (currentChapterId != null && lastChapterId != null && currentChapterId != lastChapterId) {
            if (TakimiReaderSession.onChapterChangedForTimer()) {
                TakimiReaderSession.stopAutoScroll()
                onShowMenu()
            }
        }
        if (currentChapterId != null) {
            lastChapterId = currentChapterId
            lastPageNum = parsedPage
            lastPageTimestamp = SystemClock.elapsedRealtime()
        }
    }

    LaunchedEffect(parsedPage, currentChapterId) {
        val now = SystemClock.elapsedRealtime()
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

    if (chapterBarEnabled && !menuVisible && totalPages > 1) {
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

    val etaLabel = remember(showEta, parsedPage, totalPages, avgSecPerPage) {
        if (!showEta || totalPages <= 1) return@remember null
        val remPages = (totalPages - parsedPage).coerceAtLeast(0)
        if (remPages == 0) return@remember null
        val etaSec = (remPages * avgSecPerPage).toInt()
        if (etaSec < 50) "<1 мин" else "~${ceil(etaSec / 60.0).toInt()} мин"
    }

    val timerLabel = TakimiReaderSession.formatCompactLabel(timerMode, remainingSec, remainingCh)

    if (!menuVisible && (autoScrollActive || timerLabel != null || (showPageNumber && etaLabel != null) || showEta)) {
        val pillText = buildList {
            if (autoScrollActive) {
                // Speed and pause are owned by the bottom-left control bar.
            }
            if (showPageNumber && etaLabel != null) {
                add(etaLabel)
            } else if (!autoScrollActive && timerLabel == null) {
                add("▶")
            }
            if (timerLabel != null) add("⏱ $timerLabel")
        }.joinToString(" • ")

        if (pillText.isNotEmpty()) {
            val pillBg = if (autoScrollActive && !autoScrollPaused) {
                MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
            } else {
                Color.Black.copy(alpha = 0.55f)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .navigationBarsPadding()
                    .padding(end = 12.dp, bottom = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(pillBg)
                    .combinedClickable(
                        onClick = {
                            if (!autoScrollActive) {
                                val effectiveId = TakimiChapterBridgeStore.resolvePrimaryMangaId(mangaId)
                                TakimiReaderSession.startAutoScroll(effectiveId, prefStore)
                            }
                        },
                        onLongClick = {
                            if (!autoScrollActive) {
                                TakimiReaderSession.cycleSpeedSlot(prefStore)
                                val spd = TakimiReaderSession.autoScrollSpeed.value
                                overlayContext.toast("Скорость автоскролла: %.1fx".format(spd))
                            }
                        },
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp),
            ) {
                TakimiAutoScrollPillLabel(
                    basePillText = pillText,
                    autoScrollActive = false,
                    autoScrollPaused = autoScrollPaused,
                    autoScrollSpeed = autoScrollSpeed,
                    textCruiseEnabled = false,
                    showEta = showPageNumber && etaLabel != null,
                    etaLabel = etaLabel,
                    timerLabel = timerLabel,
                )
            }
        }
    }

    if (autoScrollActive && !menuVisible) {
        var barDimmed by remember { mutableStateOf(false) }
        LaunchedEffect(lastBarInteraction, autoFadeEnabled, autoScrollPaused) {
            barDimmed = false
            if (autoFadeEnabled && !autoScrollPaused) {
                delay(3_000L)
                barDimmed = true
            }
        }
        val barAlpha by animateFloatAsState(
            targetValue = if (barDimmed) 0.22f else 1.0f,
            label = "autoscroll_bar_alpha",
        )

        Row(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .navigationBarsPadding()
                .padding(start = 10.dp, bottom = 8.dp)
                .alpha(barAlpha)
                .clip(RoundedCornerShape(20.dp))
                .background(Color.Black.copy(alpha = 0.68f))
                .padding(horizontal = 4.dp, vertical = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { TakimiReaderSession.adjustAutoScrollSpeed(-0.2f, prefStore) },
                modifier = Modifier.size(30.dp),
            ) {
                Icon(Icons.Outlined.Remove, contentDescription = "Медленнее", tint = Color.White, modifier = Modifier.size(16.dp))
            }
            Text(
                text = if (textCruiseEnabled && !autoScrollPaused && liveCruiseMultiplier < 0.94f) {
                    "%.1fx · Т".format(autoScrollSpeed * liveCruiseMultiplier)
                } else {
                    "%.1fx".format(autoScrollSpeed)
                },
                style = MaterialTheme.typography.labelSmall,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable { TakimiReaderSession.cycleSpeedSlot(prefStore) }
                    .padding(horizontal = 6.dp, vertical = 4.dp),
            )
            IconButton(
                onClick = { TakimiReaderSession.adjustAutoScrollSpeed(0.2f, prefStore) },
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

    if (expiredOpen) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.65f)),
        )
        AlertDialog(
            onDismissRequest = { TakimiReaderSession.dismissExpired() },
            title = { Text("Таймер сна") },
            text = { Text("Лимит чтения достигнут. Выйти из читалки или продолжить?") },
            confirmButton = {
                TextButton(
                    onClick = {
                        TakimiReaderSession.dismissExpired()
                        onExitReader()
                    },
                ) {
                    Text("Выйти")
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { TakimiReaderSession.startChapters(1) }) {
                        Text("+1 гл.")
                    }
                    TextButton(onClick = { TakimiReaderSession.startMinutes(15) }) {
                        Text("+15 мин")
                    }
                    TextButton(onClick = { TakimiReaderSession.dismissExpired() }) {
                        Text("Остаться")
                    }
                }
            },
        )
    }
}

@Composable
fun TakimiControlsPage(
    screenModel: ReaderSettingsScreenModel,
    onDismissSheet: () -> Unit = {},
) {
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val manga by screenModel.mangaFlow.collectAsState()
    val mangaId = manga?.id ?: -1L

    val autoScrollActive by TakimiReaderSession.autoScrollActive.collectAsState()
    val autoScrollPaused by TakimiReaderSession.autoScrollPausedByButton.collectAsState()
    val autoScrollSpeed by TakimiReaderSession.autoScrollSpeed.collectAsState()
    val timerMode by TakimiReaderSession.mode.collectAsState()
    val remainingSec by TakimiReaderSession.remainingSeconds.collectAsState()
    val remainingCh by TakimiReaderSession.remainingChapters.collectAsState()

    val showEtaPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_ETA_PREF_KEY, true) }
    val chapterBarPref = remember { prefStore.getBoolean(TakimiScanEnhancer.CHAPTER_PROGRESS_BAR_PREF_KEY, false) }
    val volKeysPref = remember { prefStore.getBoolean(TakimiReaderSession.VOL_KEYS_SPEED_PREF_KEY, true) }
    val autoFadePref = remember { prefStore.getBoolean(TakimiReaderSession.AUTOFADE_BAR_PREF_KEY, true) }
    val softStopPref = remember { prefStore.getBoolean(TakimiReaderSession.SOFT_CHAPTER_STOP_PREF_KEY, false) }
    val compactTransPref = remember { prefStore.getBoolean(TakimiReaderSession.COMPACT_TRANSITION_PREF_KEY, true) }
    val showFpsPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_FPS_HUD_PREF_KEY, false) }

    val showEta by showEtaPref.changes().collectAsState(initial = showEtaPref.get())
    val chapterBar by chapterBarPref.changes().collectAsState(initial = chapterBarPref.get())
    val volKeys by volKeysPref.changes().collectAsState(initial = volKeysPref.get())
    val autoFade by autoFadePref.changes().collectAsState(initial = autoFadePref.get())
    val softStop by softStopPref.changes().collectAsState(initial = softStopPref.get())
    val compactTrans by compactTransPref.changes().collectAsState(initial = compactTransPref.get())
    val showFps by showFpsPref.changes().collectAsState(initial = showFpsPref.get())

    val slots = remember { TakimiReaderSession.getSpeedSlots(prefStore) }
    val context = LocalContext.current

    ReaderControlSection("Автоскролл", "Скорость, пауза и управление") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = when {
                    !autoScrollActive -> "Автоскролл выключен"
                    autoScrollPaused -> "Автоскролл на паузе"
                    else -> "Автоскролл работает"
                },
                style = MaterialTheme.typography.titleMedium,
                color = if (autoScrollActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (autoScrollActive) {
                    FilledTonalButton(
                        onClick = { TakimiReaderSession.stopAutoScroll() },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Остановить автоскролл")
                    }
                } else {
                    Button(
                        onClick = {
                            val effectiveId = TakimiChapterBridgeStore.resolvePrimaryMangaId(mangaId)
                            TakimiReaderSession.startAutoScroll(effectiveId, prefStore)
                            onDismissSheet()
                        },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Запустить автоскролл")
                    }
                }
            }

            if (autoScrollActive) {
                FilledTonalButton(
                    onClick = { TakimiReaderSession.toggleAutoScrollPause() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (autoScrollPaused) "Продолжить автоскролл" else "Пауза")
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                slots.forEach { (label, spd) ->
                    FilterChip(
                        selected = abs(autoScrollSpeed - spd) < 0.06f,
                        onClick = { TakimiReaderSession.setAutoScrollSpeed(spd, prefStore) },
                        label = { Text("$label %.1fx".format(spd)) },
                    )
                }
            }

            Column {
                Text(
                    text = "Скорость для этого тайтла: %.1fx".format(autoScrollSpeed),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Slider(
                    value = autoScrollSpeed,
                    onValueChange = { TakimiReaderSession.setAutoScrollSpeed(it, prefStore) },
                    valueRange = 0.4f..6.0f,
                )
            }

            TakimiSheetSwitchRow(
                title = "Скорость кнопками громкости",
                checked = volKeys,
                onCheckedChange = { volKeysPref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Затухание мини-пульта через 3 сек",
                checked = autoFade,
                onCheckedChange = { autoFadePref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Мягкий стоп на стыке глав",
                checked = softStop,
                onCheckedChange = { softStopPref.set(it) },
            )
        }
    }

    ReaderControlSection("Таймер сна", "Остановка по времени или главам") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val activeTimer = TakimiReaderSession.formatCompactLabel(timerMode, remainingSec, remainingCh)
            Text(
                text = activeTimer ?: "Таймер выключен",
                style = MaterialTheme.typography.titleLarge,
                color = if (activeTimer != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilterChip(
                    selected = timerMode == SleepTimerMode.OFF,
                    onClick = { TakimiReaderSession.cancelSleepTimer() },
                    label = { Text("Выкл") },
                )
                listOf(15, 30, 45, 60).forEach { mins ->
                    AssistChip(
                        onClick = {
                            TakimiReaderSession.startMinutes(mins)
                            onDismissSheet()
                        },
                        label = { Text("${mins}м") },
                    )
                }
                listOf(1, 3, 5).forEach { chCount ->
                    AssistChip(
                        onClick = {
                            TakimiReaderSession.startChapters(chCount)
                            onDismissSheet()
                        },
                        label = { Text("$chCount гл.") },
                    )
                }
            }
        }
    }

    ReaderControlSection("Индикаторы", "Информация поверх страниц") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TakimiSheetSwitchRow(
                title = "Оставшееся время чтения (ETA)",
                checked = showEta,
                onCheckedChange = { showEtaPref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Тонкая полоска прогресса (2 dp)",
                checked = chapterBar,
                onCheckedChange = { chapterBarPref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Компактный разделитель глав",
                checked = compactTrans,
                onCheckedChange = { compactTransPref.set(it) },
            )
            TakimiSheetSwitchRow(
                title = "Мини-счётчик Hz / FPS в углу",
                checked = showFps,
                onCheckedChange = { showFpsPref.set(it) },
            )
        }
    }

    ReaderControlSection("Закладки", "Переход к сохранённым страницам") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val allBookmarks by TakimiPageBookmarkStore.bookmarks.collectAsState()
            val rawMangaId = TakimiReaderSession.activeRawMangaId.takeIf { it > 0L } ?: mangaId
            val mangaBookmarks = remember(allBookmarks, rawMangaId) {
                allBookmarks
                    .filter { it.mangaId == rawMangaId }
                    .sortedWith(compareByDescending<PageBookmarkEntry> { it.chapterNumber }.thenBy { it.pageIndex })
            }
            var showAddBookmarkDialog by remember { mutableStateOf(false) }

            Text(
                text = "Сохранено: ${mangaBookmarks.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            FilledTonalButton(
                onClick = { showAddBookmarkDialog = true },
                modifier = Modifier.fillMaxWidth(),
            ) {
                val curPage = TakimiReaderSession.activePageIndex + 1
                Text("Добавить закладку на стр. $curPage")
            }

            var showAllBookmarks by remember(rawMangaId) { mutableStateOf(false) }
            val visibleBookmarks = if (showAllBookmarks) mangaBookmarks else mangaBookmarks.take(6)
            visibleBookmarks.forEach { bm ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onDismissSheet()
                            if (bm.chapterId == TakimiReaderSession.activeChapterId) {
                                TakimiReaderSession.jumpToPageInCurrentChapter?.invoke(bm.pageIndex)
                            } else {
                                val intent = Intent(context, ReaderActivity::class.java).apply {
                                    putExtra("manga", rawMangaId)
                                    putExtra("chapter", bm.chapterId)
                                    putExtra("page", bm.pageIndex)
                                }
                                context.startActivity(intent)
                            }
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${bm.chapterName.ifBlank { "Гл. ${bm.chapterNumber}" }} • стр. ${bm.pageIndex + 1}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                        )
                        if (bm.label.isNotBlank()) {
                            Text(
                                text = bm.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    IconButton(
                        onClick = {
                            if (!TakimiPageBookmarkStore.removeChecked(bm.id)) {
                                context.toast("Не удалось удалить закладку. Проверьте хранилище закладок в настройках TakimiSU.")
                            }
                        },
                    ) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = "Удалить закладку",
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            if (mangaBookmarks.size > 6) {
                TextButton(
                    onClick = { showAllBookmarks = !showAllBookmarks },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (showAllBookmarks) "Свернуть список" else "Показать все закладки (${mangaBookmarks.size})")
                }
            }

            if (showAddBookmarkDialog) {
                var bmLabel by remember { mutableStateOf("") }
                val curChId = TakimiReaderSession.activeChapterId
                val curPageIdx = TakimiReaderSession.activePageIndex
                AlertDialog(
                    onDismissRequest = { showAddBookmarkDialog = false },
                    title = { Text("Закладка: стр. ${curPageIdx + 1}") },
                    text = {
                        OutlinedTextField(
                            value = bmLabel,
                            onValueChange = { bmLabel = it },
                            label = { Text("Подпись (необязательно)") },
                            singleLine = true,
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                val saved = TakimiPageBookmarkStore.addOrUpdateChecked(
                                    mangaId = rawMangaId,
                                    chapterId = curChId,
                                    chapterNumber = TakimiReaderSession.activeChapterNumber,
                                    chapterName = TakimiReaderSession.activeChapterName,
                                    pageIndex = curPageIdx,
                                    label = bmLabel,
                                )
                                if (saved) {
                                    showAddBookmarkDialog = false
                                    context.toast("Закладка на стр. ${curPageIdx + 1} сохранена")
                                } else {
                                    context.toast("Не удалось сохранить закладку. Проверьте хранилище закладок в настройках TakimiSU.")
                                }
                            },
                        ) { Text("Сохранить") }
                    },
                    dismissButton = {
                        TextButton(onClick = { showAddBookmarkDialog = false }) { Text("Отмена") }
                    },
                )
            }
        }
    }

    ReaderControlSection("Баннеры переводчиков", "Фильтр повторяющихся страниц") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val bannerEnabledPref = remember { prefStore.getBoolean(TakimiBannerFilterStore.ENABLED_PREF_KEY, true) }
            val bannerEnabled by bannerEnabledPref.changes().collectAsState(initial = bannerEnabledPref.get())
            val bannerEntries by TakimiBannerFilterStore.entries.collectAsState()
            val bannerScope = rememberCoroutineScope()

            Text(
                text = "Записей фильтра: ${bannerEntries.size}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            TakimiSheetSwitchRow(
                title = "Авто-скрытие совпавших баннеров",
                checked = bannerEnabled,
                onCheckedChange = { bannerEnabledPref.set(it) },
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        val chId = TakimiReaderSession.activeChapterId
                        val pIdx = TakimiReaderSession.activePageIndex
                        bannerScope.launch {
                            val hash = withIOContext {
                                TakimiBannerFilterStore.getOrComputePageHash(chId, pIdx)
                            }
                            if (hash == null) {
                                context.toast("Дождитесь загрузки страницы или страница однотонная")
                            } else {
                                TakimiBannerFilterStore.addBannerHash(
                                    hash = hash,
                                    label = "Стр. ${pIdx + 1}",
                                )
                                TakimiScanEnhancer.requestChapterReload()
                                onDismissSheet()
                                context.toast("Баннер добавлен в фильтр (скрывается везде)")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Скрыть стр. ${TakimiReaderSession.activePageIndex + 1} как баннер")
                }
                if (bannerEntries.isNotEmpty()) {
                    TextButton(
                        onClick = {
                            TakimiBannerFilterStore.clearAll()
                            TakimiScanEnhancer.requestChapterReload()
                            context.toast("Список баннеров очищен")
                        },
                    ) {
                        Text("Сброс")
                    }
                }
            }

            val curScanlator = TakimiReaderSession.activeScanlator.trim()
            val curTotal = TakimiReaderSession.activeTotalPages
            val curIdx = TakimiReaderSession.activePageIndex
            val isEdgePage = curTotal <= 0 || curIdx <= 1 || curIdx >= curTotal - 2
            if (curScanlator.isNotBlank() && isEdgePage) {
                OutlinedButton(
                    onClick = {
                        val chId = TakimiReaderSession.activeChapterId
                        bannerScope.launch {
                            val hash = withIOContext {
                                TakimiBannerFilterStore.getOrComputePageHash(chId, curIdx)
                            }
                            if (hash == null) {
                                context.toast("Дождитесь загрузки страницы или страница однотонная")
                            } else {
                                TakimiBannerFilterStore.addBannerHash(
                                    hash = hash,
                                    label = "Кредиты: ${curScanlator.take(24)}",
                                    scanlator = curScanlator,
                                    edgeOnly = true,
                                )
                                TakimiScanEnhancer.requestChapterReload()
                                onDismissSheet()
                                context.toast("Умный пропуск концовки/шапки включён для $curScanlator")
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Концовка/шапка (${curScanlator.take(20)}) — только края главы")
                }
            }
        }
    }

    ReaderControlSection("Восстановление чтения", "Найти текущую главу на другом источнике") {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val repairScope = rememberCoroutineScope()
            var isRepairingSource by remember { mutableStateOf(false) }
            OutlinedButton(
                enabled = !isRepairingSource && TakimiReaderSession.activeRawMangaId > 0L &&
                    TakimiReaderSession.activeChapterId > 0L,
                onClick = {
                    val requestedMangaId = TakimiReaderSession.activeRawMangaId
                    val requestedChapterId = TakimiReaderSession.activeChapterId
                    isRepairingSource = true
                    repairScope.launch {
                        try {
                            val ok = eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
                                .interceptAndOpenChapterOnAlternativeSource(
                                    context = context,
                                    mangaId = requestedMangaId,
                                    chapterId = requestedChapterId,
                                )
                            if (ok) {
                                onDismissSheet()
                            } else if (TakimiReaderSession.activeRawMangaId == requestedMangaId &&
                                TakimiReaderSession.activeChapterId == requestedChapterId
                            ) {
                                context.toast("Альтернативный источник с этой главой не найден")
                            }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (TakimiReaderSession.activeRawMangaId == requestedMangaId &&
                                TakimiReaderSession.activeChapterId == requestedChapterId
                            ) {
                                context.toast("Не удалось выполнить поиск замены")
                            }
                        } finally {
                            isRepairingSource = false
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(if (isRepairingSource) "Радар ищет замену..." else "Источник битый? Найти эту главу (Радар)")
            }
        }
    }
}

@Composable
internal fun TakimiSheetSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f).padding(end = 8.dp),
        )
        Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun TakimiAutoScrollPillLabel(
    basePillText: String,
    autoScrollActive: Boolean,
    autoScrollPaused: Boolean,
    autoScrollSpeed: Float,
    textCruiseEnabled: Boolean,
    showEta: Boolean,
    etaLabel: String?,
    timerLabel: String?,
) {
    val text = if (autoScrollActive && !autoScrollPaused && textCruiseEnabled) {
        val liveMult by TakimiTextCruiseControl.liveMultiplier.collectAsState()
        if (liveMult < 0.94f) {
            val effSpeed = (autoScrollSpeed * liveMult).coerceAtLeast(0.2f)
            buildList {
                add("▶ %.1fx·Т".format(effSpeed))
                if (showEta && etaLabel != null) add(etaLabel)
                if (timerLabel != null) add("⏱ $timerLabel")
            }.joinToString(" • ")
        } else {
            basePillText
        }
    } else {
        basePillText
    }
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        color = Color.White.copy(alpha = 0.94f),
    )
}
