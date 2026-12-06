package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.BufferedSource
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs

/**
 * Фоновый цветонезависимый анализатор плотности текста для круиз-контроля автоскролла.
 * Работает по модулю горизонтального градиента яркости и ритмике штрихов букв,
 * поэтому видит текст в белых, чёрных, цветных и полупрозрачных баблах без нейросетей.
 */
object TakimiTextCruiseControl {
    const val ENABLED_PREF_KEY = "takimisu_autoscroll_text_cruise_v1"
    const val STRENGTH_PREF_KEY = "takimisu_autoscroll_text_cruise_strength_v1"

    private const val BANDS = 24
    private const val TARGET_WIDTH = 280
    private const val CACHE_SIZE = 96

    @Volatile
    private var loaded = false

    @Volatile
    private var enabledFlag = false

    @Volatile
    private var strengthLevel = 1 // 0 = mild (0.72x), 1 = medium (0.55x), 2 = strong (0.40x)

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val densityCache = LruCache<String, FloatArray>(CACHE_SIZE)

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
        }
    }

    fun onStrengthChanged(level: Int) {
        loaded = true
        strengthLevel = level.coerceIn(0, 2)
    }

    fun getMinSpeedMultiplier(): Float = when (strengthLevel) {
        0 -> 0.72f
        2 -> 0.40f
        else -> 0.55f
    }

    private fun cacheKey(chapterId: Long, pageIndex: Int): String = "${chapterId}_$pageIndex"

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
        val norm = ((d - 0.14f) / 0.86f).coerceIn(0f, 1f)
        val minMult = getMinSpeedMultiplier()
        return 1.0f - (1.0f - minMult) * norm
    }

    /**
     * Вызывается на IO-потоке при декодировании страницы.
     * Не поглощает переданный [source] — читает через source.peek().
     */
    fun analyzeAndCache(chapterId: Long, pageIndex: Int, source: BufferedSource) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0) return
        val key = cacheKey(chapterId, pageIndex)
        if (densityCache.get(key) != null) return

        val profile = computeProfile(source) ?: return
        densityCache.put(key, profile)
    }

    private fun computeProfile(source: BufferedSource): FloatArray? {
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
            bmp.recycle()
        }
    }

    private fun analyzeBitmap(bmp: Bitmap): FloatArray? {
        val w = bmp.width
        val h = bmp.height
        if (w < 40 || h < 40) return null

        val bandTextWins = IntArray(BANDS)
        val bandTotalWins = IntArray(BANDS)
        val pixBuf = IntArray(w)
        var lumaPrev = IntArray(w)
        var lumaCurr = IntArray(w)
        var hasPrev = false

        val winW = (w / 10).coerceIn(24, 42)
        val stepY = if (h > 1800) 3 else 2

        var y = 0
        while (y < h) {
            bmp.getPixels(pixBuf, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = pixBuf[x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                lumaCurr[x] = (r * 3 + g * 6 + b) / 10
            }

            val bandIdx = ((y * BANDS) / h).coerceIn(0, BANDS - 1)
            var xStart = 1
            while (xStart + winW < w - 1) {
                val xEnd = xStart + winW
                var hEdges = 0
                var vEdges = 0
                var strokeRuns = 0
                var inRun = false
                var runLen = 0

                for (x in xStart until xEnd) {
                    val gx = abs(lumaCurr[x + 1] - lumaCurr[x - 1])
                    if (hasPrev) {
                        val gy = abs(lumaCurr[x] - lumaPrev[x])
                        if (gy >= 28) vEdges++
                    }
                    if (gx >= 28) {
                        hEdges++
                        if (!inRun) {
                            inRun = true
                            runLen = 1
                        } else {
                            runLen++
                        }
                    } else if (inRun) {
                        if (runLen in 1..6) strokeRuns++
                        inRun = false
                        runLen = 0
                    }
                }
                if (inRun && runLen in 1..6) strokeRuns++

                bandTotalWins[bandIdx]++
                // Текстовая гребёнка: минимум 3 коротких штриха, умеренная плотность краёв (14..72%),
                // и отсутствие доминирования чистых горизонтальных линий рамок
                val minEdges = (winW * 14) / 100
                val maxEdges = (winW * 72) / 100
                val notHorizontalBorder = !hasPrev || (hEdges * 10 >= vEdges * 6)
                if (strokeRuns >= 3 && hEdges in minEdges..maxEdges && notHorizontalBorder) {
                    bandTextWins[bandIdx]++
                }
                xStart += winW
            }

            val tmp = lumaPrev
            lumaPrev = lumaCurr
            lumaCurr = tmp
            hasPrev = true
            y += stepY
        }

        val raw = FloatArray(BANDS)
        for (i in 0 until BANDS) {
            val tot = bandTotalWins[i]
            if (tot > 0) {
                val ratio = bandTextWins[i].toFloat() / tot.toFloat()
                // Один речевой бабл обычно занимает ~20-35% ширины строки
                raw[i] = ((ratio - 0.05f) / 0.28f).coerceIn(0f, 1f)
            }
        }

        // Плавное сглаживание с лёгким упреждением вниз, чтобы замедление начиналось чуть до середины бабла
        val smoothed = FloatArray(BANDS)
        for (i in 0 until BANDS) {
            val prev = raw[(i - 1).coerceAtLeast(0)]
            val cur = raw[i]
            val next = raw[(i + 1).coerceAtMost(BANDS - 1)]
            smoothed[i] = (prev * 0.18f + cur * 0.52f + next * 0.30f).coerceIn(0f, 1f)
        }
        return smoothed
    }
}
