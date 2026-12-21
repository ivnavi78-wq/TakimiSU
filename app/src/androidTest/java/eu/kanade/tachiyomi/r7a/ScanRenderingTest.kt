package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.os.Debug
import android.os.PowerManager
import android.view.FrameMetrics
import android.view.Gravity
import android.view.PixelCopy
import android.view.View
import android.view.Window
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.ui.reader.ScanBenchmarkActivity
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import okio.Buffer
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs

// KMK -->
/** Test-only comparison. Render the same opaque image at native scale for each implementation. */
class ScanRenderingTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val power = checkNotNull(context.getSystemService(PowerManager::class.java))
    private val width = 384
    private val height = 513
    private val size = width * height

    private enum class Mode { OFF, CPU, AGSL, EFFECT }

    private val program = """
        uniform shader image;
        uniform float2 extent;
        half4 main(float2 p) {
            half4 c = image.eval(p);
            if (p.x < 1.0 || p.y < 1.0 || p.x >= extent.x-1.0 || p.y >= extent.y-1.0) return c;
            float3 adjacent = float3(image.eval(p + float2(1,0)).rgb) + float3(image.eval(p - float2(1,0)).rgb)
                            + float3(image.eval(p + float2(0,1)).rgb) + float3(image.eval(p - float2(0,1)).rgb);
            float3 result = (float3(c.rgb)*36.0 - adjacent*5.0)/16.0;
            return half4(clamp(result, 0.0, 1.0), c.a);
        }
    """.trimIndent()

    private fun chart(): IntArray = IntArray(size) { i ->
        val x = i % width
        val y = i / width
        val v = (3 * x + 7 * y) % 256
        when {
            y < 128 -> Color.rgb(v, v, v)
            x % 39 < 2 || y % 64 == 0 -> Color.BLACK
            x % 39 < 8 || y % 64 < 5 -> Color.WHITE
            else -> Color.rgb(v, 255 - v, (x xor y) % 256)
        }
    }

    // Independent one-pass reference, including the original outer border and 64-row boundaries.
    private fun reference(pixels: IntArray) = IntArray(size) { i ->
        if (i < width || i >= size - width || i % width == 0 || i % width == width - 1) {
            pixels[i]
        } else {
            fun channel(shift: Int): Int {
                fun value(j: Int) = (pixels[j] ushr shift) and 255
                val neighbours = value(i - 1) + value(i + 1) + value(i - width) + value(i + width)
                return ((36 * value(i) - 5 * neighbours + 8) shr 4).coerceIn(0, 255)
            }
            Color.rgb(channel(16), channel(8), channel(0))
        }
    }

    private fun bitmap(pixels: IntArray) = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
        setHasAlpha(false)
        density = Bitmap.DENSITY_NONE
        setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun pixels(bmp: Bitmap) = IntArray(size).also { bmp.getPixels(it, 0, width, 0, 0, width, height) }

    private inner class ScanView(activity: ScanBenchmarkActivity) : View(activity) {
        private val brush = Paint(0)
        private var page: Bitmap? = null
        private var geometry: ((Canvas) -> Unit)? = null

        fun show(mode: Mode, bitmap: Bitmap) {
            geometry = null
            page = bitmap
            brush.shader = null
            setRenderEffect(null)
            if (mode == Mode.AGSL || mode == Mode.EFFECT) {
                val shader = RuntimeShader(program)
                shader.setFloatUniform("extent", bitmap.width.toFloat(), bitmap.height.toFloat())
                if (mode == Mode.AGSL) {
                    val input = BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
                    input.filterMode = BitmapShader.FILTER_MODE_NEAREST
                    shader.setInputShader("image", input)
                    brush.shader = shader
                } else {
                    setRenderEffect(RenderEffect.createRuntimeShaderEffect(shader, "image"))
                }
            }
        }

        fun showViewport(mode: Mode, bitmap: Bitmap, gutter: Int? = null) {
            show(mode, bitmap)
            fun input(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                filterMode = BitmapShader.FILTER_MODE_NEAREST
            }
            // Use identical nearest-neighbour sampling to isolate filtering before vs after zoom.
            if (mode != Mode.AGSL) brush.shader = input(bitmap)
            val draws = mutableListOf<(Canvas) -> Unit>()
            if (gutter == null) {
                draws.add { canvas -> canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), brush) }
            } else {
                check(mode == Mode.AGSL)
                for (y in listOf(0, height / 2)) {
                    for (x in listOf(0, width / 2)) {
                        val right = if (x == 0) width / 2 else width
                        val bottom = if (y == 0) height / 2 else height
                        val left = maxOf(x - gutter, 0)
                        val top = maxOf(y - gutter, 0)
                        val w = minOf(width, right + gutter) - left
                        val h = minOf(height, bottom + gutter) - top
                        val tile = Bitmap.createBitmap(bitmap, left, top, w, h)
                        val kernel = RuntimeShader(program).apply {
                            setFloatUniform("extent", w.toFloat(), h.toFloat())
                            setInputShader("image", input(tile))
                        }
                        val paint = Paint(0).apply { shader = kernel }
                        draws.add { canvas ->
                            val saved = canvas.save()
                            canvas.clipRect(x, y, right, bottom)
                            canvas.translate(left.toFloat(), top.toFloat())
                            canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
                            canvas.restoreToCount(saved)
                        }
                    }
                }
            }
            geometry = { canvas ->
                val saved = canvas.save()
                canvas.scale(2f, 2f)
                canvas.translate(-99f, -126f)
                draws.forEach { it(canvas) }
                canvas.restoreToCount(saved)
            }
        }

        override fun onDraw(canvas: Canvas) {
            val draw = geometry
            if (draw != null) {
                draw(canvas)
            } else if (brush.shader == null) {
                page?.let { canvas.drawBitmap(it, 0f, 0f, brush) }
            } else {
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), brush)
            }
        }
    }

    private fun frame(view: ScanView, configure: () -> Unit = {}) {
        val done = CountDownLatch(1)
        instrumentation.runOnMainSync {
            configure()
            view.viewTreeObserver.registerFrameCommitCallback { done.countDown() }
            view.invalidate()
        }
        check(done.await(10, TimeUnit.SECONDS)) { "Missing render commit" }
    }

    private fun copy(window: Window, view: ScanView): IntArray {
        val done = CountDownLatch(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        var status = -1
        instrumentation.runOnMainSync {
            val pos = IntArray(2)
            view.getLocationInWindow(pos)
            val bounds = Rect(pos[0], pos[1], pos[0] + width, pos[1] + height)
            val request = PixelCopy.Request.Builder.ofWindow(window)
                .setSourceRect(bounds)
                .setDestinationBitmap(bitmap)
                .build()
            PixelCopy.request(request, context.mainExecutor) { result ->
                status = result.status
                done.countDown()
            }
        }
        check(done.await(10, TimeUnit.SECONDS) && status == PixelCopy.SUCCESS) { "PixelCopy failed: $status" }
        return try {
            pixels(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    private fun quality(expected: IntArray, actual: IntArray): JSONObject {
        var worst = 0
        var changed = 0
        var aboveOne = 0
        var sum = 0L
        for (i in actual.indices) {
            var error = 0
            for (shift in 0..24 step 8) {
                val delta = abs(((expected[i] ushr shift) and 255) - ((actual[i] ushr shift) and 255))
                sum += delta
                error = maxOf(error, delta)
            }
            if (error > 0) changed++
            if (error > 1) aboveOne++
            worst = maxOf(worst, error)
        }
        return JSONObject().put("max", worst).put("changed", changed).put("aboveOne", aboveOne).put("sum", sum)
    }

    private fun sample(activity: ScanBenchmarkActivity, view: ScanView, mode: Mode, page: Bitmap, target: IntArray): JSONObject {
        val start = System.nanoTime()
        frame(view) { view.show(mode, page) }
        val firstUs = (System.nanoTime() - start) / 1000
        repeat(5) { frame(view) }
        val quality = quality(target, copy(activity.window, view))
        val memory = JSONArray()
        fun sampleMemory() {
            val info = Debug.MemoryInfo()
            Debug.getMemoryInfo(info)
            memory.put(JSONArray().put(info.totalPss).put(info.getMemoryStat("summary.graphics")?.toLongOrNull() ?: -1))
        }
        sampleMemory()
        val thermal = power.currentThermalStatus
        val capture = FrameCapture(activity.window)
        val drawStart = System.nanoTime()
        capture.use { repeat(36) { frame(view) } }
        val elapsedUs = (System.nanoTime() - drawStart) / 1000
        sampleMemory()
        val timings = JSONArray()
        capture.frames.forEach {
            val total = it.getMetric(FrameMetrics.TOTAL_DURATION)
            val deadline = it.getMetric(FrameMetrics.DEADLINE)
            val gpu = it.getMetric(FrameMetrics.GPU_DURATION)
            if (total > 0 && deadline > 0) timings.put(JSONArray().put(total).put(deadline).put(gpu))
        }
        check(timings.length() > 0) { "No valid FrameMetrics samples" }
        return JSONObject().put("mode", mode.name).put("firstUs", firstUs).put("quality", quality)
            .put("framesNs", timings).put("lost", capture.dropped).put("elapsedUs", elapsedUs)
            .put("memoryKiB", memory).put("thermal", JSONArray().put(thermal).put(power.currentThermalStatus))
    }

    // Run after all timing rounds. The crop crosses both tile seams and is off centre.
    private fun viewport(activity: ScanBenchmarkActivity, view: ScanView, raw: Bitmap, cpu: Bitmap): JSONObject {
        fun capture(mode: Mode, source: Bitmap, gutter: Int? = null): IntArray {
            frame(view) { view.showViewport(mode, source, gutter) }
            repeat(2) { frame(view) }
            return copy(activity.window, view)
        }
        val target = capture(Mode.CPU, cpu)
        val expected = pixels(cpu)
        val exact = IntArray(size) { i -> expected[(126 + i / width / 2) * width + 99 + i % width / 2] }
        val result = JSONObject().put("control", quality(exact, target))
        result.put("unfiltered", quality(target, capture(Mode.OFF, raw)))
        result.put("shader", quality(target, capture(Mode.AGSL, raw)))
        result.put("effect", quality(target, capture(Mode.EFFECT, raw)))
        result.put("tiles", quality(target, capture(Mode.AGSL, raw, 0)))
        result.put("overlap", quality(target, capture(Mode.AGSL, raw, 1)))
        return result
    }

    /** Keep long-page probes out of the timed frame runs. Sample PSS separately from the timed pass. */
    private fun measureLongPage(): JSONObject {
        val tall = Bitmap.createBitmap(384, 4097, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            tall.eraseColor(Color.LTGRAY)
            val canvas = Canvas(tall)
            val ink = Paint().apply { color = Color.DKGRAY }
            for (y in 32..4096 step 32) canvas.drawRect(0f, y - 1f, 384f, y + 1f, ink)
            val output = Buffer()
            check(tall.compress(Bitmap.CompressFormat.JPEG, 96, output.outputStream()))
            output.readByteArray()
        } finally {
            tall.recycle()
        }
        val prefs = Injekt.get<PreferenceStore>()
        val filters = listOf(
            TakimiScanEnhancer.GAP_TRIM_PREF_KEY,
            TakimiScanEnhancer.SEAM_TRIM_PREF_KEY,
            TakimiScanEnhancer.SMART_AMOLED_BW_PREF_KEY,
            TakimiScanEnhancer.SHARPEN_PREF_KEY,
        ).map { prefs.getBoolean(it, false) }
        val before = filters.map { if (it.isSet()) it.get() else null }
        try {
            filters.forEachIndexed { index, setting -> setting.set(index == filters.lastIndex) }
            fun render(probe: () -> Unit): Bitmap = (
                TakimiScanEnhancer.processImageForDisplay(
                    context.resources,
                    Buffer().write(jpeg),
                    true,
                    prefs,
                    checkActive = probe,
                ) as BitmapDrawable
                ).bitmap
            val samples = mutableListOf<Long>()
            fun sample() {
                samples.add(Debug.getPss())
            }
            sample()
            var visit = 0
            val measured = render { if (visit++ % 8 == 0) sample() }
            try {
                sample()
                check(measured.height == 4097 && measured.width == 384 && samples.size > 4)
            } finally {
                measured.recycle()
            }
            val times = JSONArray()
            repeat(3) {
                val start = System.nanoTime()
                val page = render {}
                times.put((System.nanoTime() - start) / 1000L)
                page.recycle()
            }
            // The gallery gets the original JPEG; display sharpening must never change the saved page.
            val uri = ImageSaver(context).save(
                Image.Page({ jpeg.inputStream() }, "reader-scan-${System.nanoTime()}", Location.Pictures.create()),
            )
            try {
                checkNotNull(context.contentResolver.openInputStream(uri)).use { check(jpeg.contentEquals(it.readBytes())) }
            } finally {
                check(context.contentResolver.delete(uri, null, null) == 1)
            }
            return JSONObject().put("width", 384).put("height", 4097)
                .put("pssSamples", samples.size).put("pssStartKiB", samples.first()).put("pssMaxKiB", samples.max())
                .put("displayUs", times).put("galleryOriginal", true)
        } finally {
            filters.forEachIndexed { index, setting ->
                val value = before[index]
                if (value == null) setting.delete() else setting.set(value)
            }
        }
    }

    @Test
    fun compareScanRendering() {
        val raw = chart()
        val expected = reference(raw)
        val original = bitmap(raw)
        val cpu = bitmap(raw)
        val kernel = JSONArray()
        repeat(5) {
            cpu.setPixels(raw, 0, width, 0, 0, width, height)
            val start = System.nanoTime()
            TakimiScanEnhancer.applyLightSharpenStreaming(cpu) {}
            kernel.put((System.nanoTime() - start) / 1000)
            check(pixels(cpu).contentEquals(expected)) { "CPU sharpening differs at chunk boundaries or edges" }
        }
        check(raw.count { it == Color.BLACK } != expected.count { it == Color.BLACK })
        val intent = Intent(context, ScanBenchmarkActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as ScanBenchmarkActivity
        try {
            lateinit var view: ScanView
            instrumentation.runOnMainSync {
                view = ScanView(activity)
                activity.setContentView(view, FrameLayout.LayoutParams(width, height, Gravity.CENTER))
            }
            instrumentation.waitForIdleSync()
            check(view.isHardwareAccelerated && view.width == width && view.height == height)
            val rows = JSONArray()
            repeat(3) { round ->
                for (index in Mode.entries.indices) {
                    val mode = Mode.entries[(index + round) % Mode.entries.size]
                    val page = if (mode == Mode.CPU) cpu else original
                    val target = if (mode == Mode.OFF) raw else expected
                    rows.put(sample(activity, view, mode, page, target))
                }
            }
            val report = JSONObject().put("width", width).put("height", height)
                .put("cpuKernelUs", kernel).put("runs", rows)
                .put("zoom2x", viewport(activity, view, original, cpu))
                .put("longPage", measureLongPage())
            File(context.filesDir, "scan-rendering.json").writeText(report.toString())
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
// KMK <--
