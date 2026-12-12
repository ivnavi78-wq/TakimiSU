package eu.kanade.tachiyomi.r7a

// KMK -->
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.presentation.reader.ReaderIdleStatus
import eu.kanade.tachiyomi.r7a.FixtureUi.clickable
import eu.kanade.tachiyomi.r7a.FixtureUi.tap
import eu.kanade.tachiyomi.r7a.FixtureUi.visible
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderAutoScrollControls
import eu.kanade.tachiyomi.util.view.setComposeContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.math.abs

class ReaderControlsTest {
    @Test
    fun idleReaderStatus() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        val mode = mutableStateOf(0)
        var taps = 0
        val density = context.resources.displayMetrics.density
        try {
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    val small = mode.value == 1
                    CompositionLocalProvider(LocalDensity provides Density(density, if (small) 1.6f else 1f)) {
                        Box(Modifier.fillMaxSize().background(if (small) Color.Black else Color.White), contentAlignment = Alignment.Center) {
                            Box(Modifier.widthIn(max = if (small) 208.dp else 380.dp)) {
                                ReaderIdleStatus(
                                    page = when (mode.value) {
                                        0 -> "17"
                                        1 -> "116–117"
                                        else -> ""
                                    },
                                    total = if (small) 180 else 18,
                                    showLauncher = true,
                                    eta = listOf("<1 мин", "~27 мин", "~4 мин")[mode.value],
                                    timer = if (small) "15:30" else null,
                                    start = { taps++ },
                                    cycle = {},
                                )
                            }
                        }
                    }
                }
            }
            for (small in listOf(false, true)) {
                instrumentation.runOnMainSync { mode.value = if (small) 1 else 0 }
                val page = Rect().also { visible(if (small) "116–117" else "17 из 18").getBoundsInScreen(it) }
                val time = Rect().also { clickable(if (small) "~27 мин" else "<1 мин").getBoundsInScreen(it) }
                assertTrue("overlap $page $time", !Rect.intersects(page, time))
                assertTrue(time.width() >= 48 * density - 1 && time.height() >= 48 * density - 1)
                if (!small) assertTrue(kotlin.math.abs(page.centerY() - time.centerY()) <= 2)
                val strip = Rect(0, minOf(page.top, time.top) - 12, activity.window.decorView.width, maxOf(page.bottom, time.bottom) + 12)
                val bitmap = Bitmap.createBitmap(strip.width(), strip.height(), Bitmap.Config.ARGB_8888)
                try {
                    val result = CompletableFuture<Int>()
                    PixelCopy.request(activity.window, strip, bitmap, { result.complete(it) }, Handler(Looper.getMainLooper()))
                    assertEquals(PixelCopy.SUCCESS, result.get(10, TimeUnit.SECONDS).toInt())
                    File(context.filesDir, "idle-$small.png").outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    bitmap.recycle()
                }
            }
            instrumentation.runOnMainSync { mode.value = 2 }
            tap("~4 мин")
            assertEquals(1, taps)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun compactReaderControls() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        val narrow = mutableStateOf(false)
        val taps = mutableListOf<Int>()
        val labels = listOf("Медленнее", "2,2× Т", "Быстрее", "Приостановить автопрокрутку", "Остановить автопрокрутку")
        val density = context.resources.displayMetrics.density
        try {
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    val small = narrow.value
                    CompositionLocalProvider(LocalDensity provides Density(density, if (small) 1.3f else 1f)) {
                        Box(Modifier.fillMaxSize().background(if (small) Color.Black else Color.White), contentAlignment = Alignment.Center) {
                            Box(Modifier.widthIn(max = if (small) 236.dp else 420.dp)) {
                                ReaderAutoScrollControls(
                                    status = if (small) "16–17 / 180  ·  ~27 мин" else "2 / 10  ·  ~3 мин",
                                    speed = labels[1],
                                    paused = false,
                                    barAlpha = if (small) 0.22f else 1f,
                                    slower = { taps.add(0) },
                                    cycle = { taps.add(1) },
                                    faster = { taps.add(2) },
                                    togglePause = { taps.add(3) },
                                    stop = { taps.add(4) },
                                )
                            }
                        }
                    }
                }
            }
            for (small in listOf(false, true)) {
                instrumentation.runOnMainSync { narrow.value = small }
                val status = Rect().also { visible(if (small) "~27 мин" else "~3 мин").getBoundsInScreen(it) }
                instrumentation.waitForIdleSync()
                val buttons = labels.map { name -> Rect().also { clickable(name).getBoundsInScreen(it) } }
                val panel = Rect(buttons.first()).apply { buttons.forEach { union(it) } }
                val window = activity.window
                val center = window.decorView.width / 2
                assertTrue("status $status, panel $panel", status.bottom <= panel.top + 1 && abs(status.centerX() - center) <= 2)
                assertTrue("panel $panel", abs(panel.centerX() - center) <= 2)
                assertEquals(small, buttons[3].top >= buttons[2].bottom - 1)
                buttons.forEachIndexed { index, area ->
                    assertTrue("small target $area", area.width() >= 48 * density - 1 && area.height() >= 48 * density - 1)
                    assertTrue(buttons.drop(index + 1).none { Rect.intersects(it, area) })
                }
                val frame = Rect(0, status.top - (12 * density).toInt(), window.decorView.width, panel.bottom + (12 * density).toInt())
                val bitmap = Bitmap.createBitmap(frame.width(), frame.height(), Bitmap.Config.ARGB_8888)
                try {
                    val result = CompletableFuture<Int>()
                    PixelCopy.request(window, frame, bitmap, { result.complete(it) }, Handler(Looper.getMainLooper()))
                    assertEquals(PixelCopy.SUCCESS, result.get(10, TimeUnit.SECONDS).toInt())
                    File(context.filesDir, "controls-$small.png").outputStream().use {
                        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    bitmap.recycle()
                }
                labels.forEach { tap(it) }
            }
            assertEquals(List(10) { it % 5 }, taps)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
// KMK <--
