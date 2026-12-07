package eu.kanade.tachiyomi.ui.reader

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.buffer
import okio.source
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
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
import kotlin.math.max
import kotlin.math.min

/**
 * Фоновый 2D-анализатор плотности текста v3 (TakimiSU v2.6.3):
 * - проверяет одновременно горизонтальные (gx) и вертикальные (gy) штрихи —
 *   отсекает дверные косяки, рамки панелей, столбы и вертикальный арт;
 * - требует однородную слабонасыщенную подложку бабла вокруг штрихов —
 *   отсекает цветные звуковые эффекты (SFX), мрамор/градиенты и фоновый арт;
 * - требует подтверждение минимум в 2 строках полосы — отсекает тонкие водяные знаки.
 */
object TakimiTextCruiseControl {
    const val ENABLED_PREF_KEY = "takimisu_autoscroll_text_cruise_v1"
    const val STRENGTH_PREF_KEY = "takimisu_autoscroll_text_cruise_strength_v1"

    private const val BANDS = 32
    private const val TARGET_WIDTH = 220
    private const val TARGET_SAMPLE_ROWS = 200
    private const val CACHE_SIZE = 96

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val backgroundDispatcher = Dispatchers.Default.limitedParallelism(1)

    private val lock = Any()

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
    private val pendingKeys = ConcurrentHashMap<String, Any>()
    private var analysisGeneration = 0L
    private val analysisJob = SupervisorJob()
    private val asyncAnalysisMutex = Mutex()
    private val bgScope = CoroutineScope(analysisJob + backgroundDispatcher)

    fun reloadFromStore(preferenceStore: PreferenceStore = Injekt.get()) {
        synchronized(lock) {
            loaded = false
            loadLocked(preferenceStore)
        }
    }

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            loadLocked(preferenceStore)
        }
    }

    private fun loadLocked(preferenceStore: PreferenceStore) {
        val en = preferenceStore.getBoolean(ENABLED_PREF_KEY, false).get()
        val st = preferenceStore.getInt(STRENGTH_PREF_KEY, 1).get().coerceIn(0, 2)
        enabledFlag = en
        strengthLevel = st
        _enabled.value = en
        loaded = true
    }

    fun cancelPendingAnalysis() {
        synchronized(lock) {
            analysisGeneration++
            analysisJob.cancelChildren()
            pendingKeys.clear()
            _liveMultiplier.value = 1.0f
        }
    }

    fun isEnabled(): Boolean = enabledFlag

    fun onEnabledChanged(value: Boolean) {
        synchronized(lock) {
            loaded = true
            enabledFlag = value
            _enabled.value = value
            if (!value) {
                cancelPendingAnalysis()
                densityCache.evictAll()
                _liveMultiplier.value = 1.0f
            }
        }
    }

    fun onStrengthChanged(level: Int) {
        synchronized(lock) {
            loaded = true
            strengthLevel = level.coerceIn(0, 2)
        }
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
        // A text bubble may occupy only a fraction of a vertical band.
        if (d <= 0.12f) return 1.0f
        val norm = ((d - 0.12f) / 0.48f).coerceIn(0f, 1f)
        val minMult = getMinSpeedMultiplier()
        return 1.0f - (1.0f - minMult) * norm
    }

    fun analyzeAndCacheFromBitmap(chapterId: Long, pageIndex: Int, bmp: Bitmap) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0 || bmp.isRecycled) return
        val key = cacheKey(chapterId, pageIndex)
        val generation = synchronized(lock) {
            if (!enabledFlag || densityCache.get(key) != null) return
            analysisGeneration
        }
        val profile = analyzeBitmap(bmp) ?: return
        synchronized(lock) {
            if (enabledFlag && generation == analysisGeneration) densityCache.put(key, profile)
        }
    }

    fun analyzeAndCache(chapterId: Long, pageIndex: Int, source: BufferedSource) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0) return
        val key = cacheKey(chapterId, pageIndex)
        val generation = synchronized(lock) {
            if (!enabledFlag || densityCache.get(key) != null) return
            analysisGeneration
        }

        val profile = computeProfileFromSource(source) ?: return
        synchronized(lock) {
            if (enabledFlag && generation == analysisGeneration) densityCache.put(key, profile)
        }
    }

    fun ensureAnalyzedAsync(chapterId: Long, pageIndex: Int, streamFn: (() -> InputStream)?) {
        if (!enabledFlag || chapterId <= 0L || pageIndex < 0 || streamFn == null) return
        val key = cacheKey(chapterId, pageIndex)
        synchronized(lock) {
            if (!enabledFlag || densityCache.get(key) != null) return
            val token = Any()
            if (pendingKeys.putIfAbsent(key, token) != null) return
            val job = bgScope.launch {
                runCatching {
                    asyncAnalysisMutex.withLock {
                        if (!enabledFlag || densityCache.get(key) != null) return@withLock
                        withContext(Dispatchers.IO) {
                            currentCoroutineContext().ensureActive()
                            streamFn().source().buffer().use { src ->
                                analyzeAndCache(chapterId, pageIndex, src)
                            }
                        }
                    }
                }.onFailure { if (it is CancellationException) throw it }
            }
            job.invokeOnCompletion { pendingKeys.remove(key, token) }
        }
    }

    private fun computeProfileFromSource(source: BufferedSource): FloatArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching {
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        }.onFailure { if (it is CancellationException) throw it }
        val origW = bounds.outWidth
        val origH = bounds.outHeight
        if (origW < 48 || origH < 48) return null

        var sample = 1
        while (origW / (sample * 2) >= TARGET_WIDTH) {
            sample *= 2
        }
        // Extremely tall webtoons can still decode to huge bitmaps after width sampling.
        while ((origW.toLong() / sample) * (origH.toLong() / sample) > 4_000_000L) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val bmp = runCatching {
            source.peek().inputStream().use { BitmapFactory.decodeStream(it, null, decodeOpts) }
        }.onFailure { if (it is CancellationException) throw it }.getOrNull() ?: return null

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
        val belowBuf = IntArray(w)
        val luma = IntArray(tw)
        val chroma = IntArray(tw)
        val lumaBelow = IntArray(tw)

        val bandScoreSum = FloatArray(BANDS)
        val bandRowCount = IntArray(BANDS)
        val bandHitRows = IntArray(BANDS)

        val winW = 30.coerceAtMost(tw - 2)
        val winStep = 22
        val stepY = (h / TARGET_SAMPLE_ROWS).coerceAtLeast(3)
        val dy = (w / 100).coerceIn(2, 6).coerceAtMost(h - 1)

        var y = 0
        while (y < h) {
            bmp.getPixels(rowBuf, 0, w, 0, y, w, 1)
            val y2 = (y + dy).coerceAtMost(h - 1)
            bmp.getPixels(belowBuf, 0, w, 0, y2, w, 1)

            for (tx in 0 until tw) {
                val x0 = (tx * w) / tw
                val x1 = (((tx + 1) * w) / tw).coerceAtLeast(x0 + 1).coerceAtMost(w)
                val cnt = x1 - x0
                var sumL = 0
                var sumC = 0
                var sumL2 = 0
                for (sx in x0 until x1) {
                    val p = rowBuf[sx]
                    val r = (p shr 16) and 0xFF
                    val g = (p shr 8) and 0xFF
                    val b = p and 0xFF
                    sumL += (r * 77 + g * 150 + b * 29) shr 8
                    sumC += max(r, max(g, b)) - min(r, min(g, b))

                    val p2 = belowBuf[sx]
                    val r2 = (p2 shr 16) and 0xFF
                    val g2 = (p2 shr 8) and 0xFF
                    val b2 = p2 and 0xFF
                    sumL2 += (r2 * 77 + g2 * 150 + b2 * 29) shr 8
                }
                luma[tx] = sumL / cnt
                chroma[tx] = sumC / cnt
                lumaBelow[tx] = sumL2 / cnt
            }

            var textWindows = 0
            var xStart = 1
            while (xStart + winW < tw - 1) {
                val xEnd = xStart + winW
                var sharpEdges = 0
                var vertEdges = 0
                var midNoise = 0
                var flatPx = 0
                var coloredFlatPx = 0
                var minFlatL = 255
                var maxFlatL = 0
                var strokeRuns = 0
                var inRun = false
                var runLen = 0

                for (x in xStart until xEnd) {
                    val gx = abs(luma[x + 1] - luma[x - 1])
                    val gy = abs(luma[x] - lumaBelow[x])
                    if (gx >= 42) {
                        sharpEdges++
                        if (gy >= 26) vertEdges++
                        if (!inRun) {
                            inRun = true
                            runLen = 1
                        } else {
                            runLen++
                        }
                    } else {
                        if (gx < 12) {
                            flatPx++
                            val lv = luma[x]
                            if (lv < minFlatL) minFlatL = lv
                            if (lv > maxFlatL) maxFlatL = lv
                            if (chroma[x] > 42) coloredFlatPx++
                        } else {
                            midNoise++
                        }
                        if (inRun) {
                            if (runLen in 1..4) strokeRuns++
                            inRun = false
                            runLen = 0
                        }
                    }
                }
                if (inRun && runLen in 1..4) strokeRuns++

                val flatSpread = if (flatPx > 0) (maxFlatL - minFlatL) else 255
                if (
                    strokeRuns >= 4 &&
                    sharpEdges in 6..22 &&
                    vertEdges >= 3 &&
                    flatPx >= winW / 3 &&
                    flatSpread <= 48 &&
                    coloredFlatPx * 3 <= flatPx &&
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
                bandHitRows[bandIdx]++
                bandScoreSum[bandIdx] += 0.58f
            } else if (textWindows >= 2) {
                bandHitRows[bandIdx]++
                bandScoreSum[bandIdx] += 1.0f
            }
            y += stepY
        }

        val raw = FloatArray(BANDS)
        for (i in 0 until BANDS) {
            val cnt = bandRowCount[i]
            if (cnt > 0 && bandHitRows[i] >= 2) {
                // Normalize sparse but repeated stroke evidence rather than requiring
                // most of the band to be filled with text.
                raw[i] = (bandScoreSum[i] / (cnt.toFloat() * 0.5f)).coerceIn(0f, 1f)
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
