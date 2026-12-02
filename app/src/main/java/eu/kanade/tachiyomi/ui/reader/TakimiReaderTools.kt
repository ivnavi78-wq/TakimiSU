package eu.kanade.tachiyomi.ui.reader

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.ceil

enum class SleepTimerMode {
    OFF,
    MINUTES,
    END_OF_CHAPTER,
}

object TakimiReaderSession {
    const val SHOW_ETA_PREF_KEY = "takimisu_reader_show_eta_v1"

    private val _dialogOpen = MutableStateFlow(false)
    val dialogOpen: StateFlow<Boolean> = _dialogOpen.asStateFlow()

    private val _mode = MutableStateFlow(SleepTimerMode.OFF)
    val mode: StateFlow<SleepTimerMode> = _mode.asStateFlow()

    private val _remainingSeconds = MutableStateFlow(0)
    val remainingSeconds: StateFlow<Int> = _remainingSeconds.asStateFlow()

    private val _expiredDialogOpen = MutableStateFlow(false)
    val expiredDialogOpen: StateFlow<Boolean> = _expiredDialogOpen.asStateFlow()

    fun openDialog() {
        _dialogOpen.value = true
    }

    fun closeDialog() {
        _dialogOpen.value = false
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
}

@Composable
fun BoxScope.TakimiReaderOverlay(
    menuVisible: Boolean,
    showPageNumber: Boolean,
    currentPageText: String,
    totalPages: Int,
    currentChapterId: Long?,
    onShowMenu: () -> Unit,
    onExitReader: () -> Unit,
) {
    val prefStore = remember { Injekt.get<PreferenceStore>() }
    val showEtaPref = remember { prefStore.getBoolean(TakimiReaderSession.SHOW_ETA_PREF_KEY, true) }
    val showEta by showEtaPref.changes().collectAsState(initial = showEtaPref.get())

    val dialogOpen by TakimiReaderSession.dialogOpen.collectAsState()
    val timerMode by TakimiReaderSession.mode.collectAsState()
    val remainingSec by TakimiReaderSession.remainingSeconds.collectAsState()
    val expiredOpen by TakimiReaderSession.expiredDialogOpen.collectAsState()

    DisposableEffect(Unit) {
        onDispose {
            TakimiReaderSession.cancel()
            TakimiReaderSession.closeDialog()
        }
    }

    LaunchedEffect(timerMode) {
        if (timerMode == SleepTimerMode.MINUTES) {
            while (TakimiReaderSession.mode.value == SleepTimerMode.MINUTES) {
                delay(1_000L)
                val expired = TakimiReaderSession.tickOneSecond()
                if (expired) {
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

    if (!menuVisible && (timerLabel != null || (showPageNumber && etaLabel != null))) {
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

    if (dialogOpen) {
        AlertDialog(
            onDismissRequest = { TakimiReaderSession.closeDialog() },
            title = { Text("Таймер сна и ETA (TakimiSU)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (timerLabel != null) {
                        Text(
                            text = "Активен таймер: $timerLabel",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                    Text(
                        text = "Остановить чтение через:",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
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
                        Text(
                            text = "Показывать ETA главы",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Switch(
                            checked = showEta,
                            onCheckedChange = { showEtaPref.set(it) },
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
