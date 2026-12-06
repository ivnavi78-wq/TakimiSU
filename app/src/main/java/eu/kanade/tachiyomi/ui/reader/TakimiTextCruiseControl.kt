package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.BufferedSource
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import kotlin.math.min

/**
 * Фоновый цветонезависимый анализатор плотности текста v2:
 * - усреднение по бинам (без перескока тонких штрихов букв);
 * - построчный пиковый детектор (видит даже один узкий бабл в строке);
 * - фильтр "резкие штрихи + ровная подложка против градиентного шума арта",
 *   поэтому реагирует на белые, чёрные, цветные и полупрозрачные баблы, отсекая волосы/экшен.
 */
object TakimiTextCruiseControl {
    const val ENABLED_PREF_KEY = "takimisu_autoscroll_text_cruise_v1"
    const val STRENGTH_PREF_KEY = "takimisu_autoscroll_text_cruise_strength_v1"

    private const val BANDS = 32
    private const val TARGET_WIDTH = 200
    private const val TARGET_SAMPLE_ROWS = 192
    private const val CACHE_SIZE = 96

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val backgroundDispatcher = Dispatchers.Default.limitedParallelism(1)

    @Volatile
    private var loaded = false

    @Volatile
    private var enabledFlag = false

    @Volatile
    private var strengthLevel = 1 // 0 = mild (0.70x), 1 = medium (0.52x), 2 = strong (0.38x)

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _liveMultiplier = MutableStateFlow(1.0f)
    val liveMultiplier: StateFlow<Float> = _liveMultiplier.asStateFlow()

    private val densityCache = LruCache<String, FloatArray>(CACHE_SIZE)

    fun reloadFromStore(preferenceStore: PreferenceStore = Injekt.get()) {
        loaded = false
        ensureLoaded(preferenceStore)
    }

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        loaded = true
        val en = preferenceStore.getBoolean(ENABLED_PREF_KEY, false).get()
        val st = preferenceStore.getInt(STRENGTH_PREF_KEY, 1).get().coerceIn(0, 2)
        enabledFlag = en
        strengthLevel = st
        _enabled.value = en
    }

    fun isEnabled(): Boolean = enabledFlag

    fun onEnabledChanged(value: Boolean) {
        loaded = true
        enabledFlag = value
        _enabled.value = value
        if (!value) {
            densityCache.evictAll()
            _liveMultiplier.value = 1.0f
        }
    }

    fun onStrengthChanged(level: Int) {
        loaded = true
        strengthLevel = level.coerceIn(0, 2)
    }

    fun publishLiveMultiplier(mult: Float) {
        val clamped = mult.coerceIn(0.3f, 1.0f)
        if (abs(_liveMultiplier.value - clamped) >= 0.04f) {
            _liveMultiplier.value = clamped
        }
    }

    fun resetLiveMultiplier() {
        if (_liveMultiplier.value != 1.0f) {
            _liveMultiplier.value = 1.0f
        }
    }

    fun getMinSpeedMultiplier(): Float = when (strengthLevel) {
        0 -> 0.70f
        2 -> 0.38f
        else -> 0.52f
    }

    private fun cacheKey(chapterId: Long, pageIndex: Int): String = "${chapterId}_$pageIndex"

    fun hasProfile(chapterId: Long, pageIndex: Int): Boolean {
        if (chapterId <= 0L || pageIndex < 0) return false
        return densityCache.get(cacheKey(chapterId, pageIndex)) != null
    }

    fun sampleDensity(chapterId: Long, pageIndex: Int, relY: Float): Float {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0) return 0f
        val profile = densityCache.get(cacheKey(chapterId, pageIndex)) ?: return 0f
        if (profile.isEmpty()) return 0f
        val pos = (relY.coerceIn(0f, 0.999f) * (profile.size - 1))
        val idx0 = pos.toInt().coerceIn(0, profile.lastIndex)
        val idx1 = (idx0 + 1).coerceAtMost(profile.lastIndex)
        val frac = pos - idx0
        return profile[idx0] * (1f - frac) + profile[idx1] * frac
    }

    fun densityToSpeedMultiplier(density: Float): Float {
        val d = density.coerceIn(0f, 1f)
        if (d <= 0.14f) return 1.0f
        val norm = ((d - 0.14f) / 0.56f).coerceIn(0f, 1f)
        val minMult = getMinSpeedMultiplier()
        return 1.0f - (1.0f - minMult) * norm
    }

    fun analyzeAndCacheFromBitmap(chapterId: Long, pageIndex: Int, bmp: Bitmap) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0 || bmp.isRecycled) return
        val key = cacheKey(chapterId, pageIndex)
        if (densityCache.get(key) != null) return
        val profile = analyzeBitmap(bmp) ?: return
        densityCache.put(key, profile)
    }

    fun analyzeAndCache(chapterId: Long, pageIndex: Int, source: BufferedSource) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0) return
        val key = cacheKey(chapterId, pageIndex)
        if (densityCache.get(key) != null) return

        val profile = computeProfileFromSource(source) ?: return
        densityCache.put(key, profile)
    }

    private fun computeProfileFromSource(source: BufferedSource): FloatArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        }
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW < 48 || origH < 48) return null

        var sample = 1
        while (origW / (sample * 2) >= TARGET_WIDTH) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = runCatching {
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        }.getOrNull() ?: return null

        return try {
            analyzeBitmap(bmp)
        } finally {
            if (!bmp.isRecycled) bmp.recycle()
        }
    }

    private fun analyzeBitmap(bmp: Bitmap): FloatArray? {
        val w = bmp.width
        val h = bmp.height
        if (w < 48 || h < 48) return null

        val tw = min(w, TARGET_WIDTH)
        val rowBuf = IntArray(w)
        val luma = IntArray(tw)

        val bandScoreSum = FloatArray(BANDS)
        val bandRowCount = IntArray(BANDS)

        val winW = 26.coerceAtMost(tw - 2)
        val winStep = 13
        val stepY = (h / TARGET_SAMPLE_ROWS).coerceAtLeast(2)

        var y = 0
        while (y < h) {
            bmp.getPixels(rowBuf, 0, w, 0, y, w, 1)
            // Усреднение по бину (x0..x1), чтобы не перескакивать тонкие штрихи букв
            for (tx in 0 until tw) {
                val x0 = (tx * w) / tw
                val x1 = (((tx + 1) * w) / tw).coerceAtLeast(x0 + 1).coerceAtMost(w)
                var sumL = 0
                for (sx in x0 until x1) {
                    val p = rowBuf[sx]
                    sumL += (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                }
                luma[tx] = sumL / (x1 - x0)
            }

            var textWindows = 0
            var xStart = 1
            while (xStart + winW < tw - 1) {
                val xEnd = xStart + winW
                var sharpEdges = 0
                var midNoise = 0
                var flatPx = 0
                var strokeRuns = 0
                var inRun = false
                var runLen = 0

                for (x in xStart until xEnd) {
                    val gx = abs(luma[x + 1] - luma[x - 1])
                    if (gx >= 36) {
                        sharpEdges++
                        if (!inRun) {
                            inRun = true
                            runLen = 1
                        } else {
                            runLen++
                        }
                    } else {
                        if (gx < 14) {
                            flatPx++
                        } else {
                            midNoise++
                        }
                        if (inRun) {
                            if (runLen in 1..5) strokeRuns++
                            inRun = false
                            runLen = 0
                        }
                    }
                }
                if (inRun && runLen in 1..5) strokeRuns++

                // Сигнатура текста в бабле (белом/чёрном/цветном/прозрачном):
                // 3+ резких штриха + ровные промежутки подложки + низкая доля градиентного арт-шума
                if (
                    strokeRuns >= 3 &&
                    sharpEdges in 4..18 &&
                    flatPx >= winW / 4 &&
                    sharpEdges * 2 >= midNoise
                ) {
                    textWindows++
                    if (textWindows >= 2) break
                }
                xStart += winStep
            }

            val bandIdx = ((y * BANDS) / h).coerceIn(0, BANDS - 1)
            bandRowCount[bandIdx]++
            if (textWindows == 1) {
                bandScoreSum[bandIdx] += 0.78f
            } else if (textWindows >= 2) {
                bandScoreSum[bandIdx] += 1.0f
            }
            y += stepY
        }

        val raw = FloatArray(BANDS)
        for (i in 0 until BANDS) {
            val cnt = bandRowCount[i]
            if (cnt > 0) {
                raw[i] = (bandScoreSum[i] / cnt.toFloat()).coerceIn(0f, 1f)
            }
        }

        val smoothed = FloatArray(BANDS)
        for (i in 0 until BANDS) {
            val prev = raw[(i - 1).coerceAtLeast(0)]
            val cur = raw[i]
            val next = raw[(i + 1).coerceAtMost(BANDS - 1)]
            smoothed[i] = (prev * 0.15f + cur * 0.55f + next * 0.30f).coerceIn(0f, 1f)
        }
        return smoothed
    }
}
