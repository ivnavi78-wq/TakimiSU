package eu.kanade.tachiyomi.ui.reader

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.ImageUtil
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class ScanGpuPreset(val code: String, val label: String) {
    OFF("off", "Оригинал"),
    CRISP_BW("crisp_bw", "Чёткий Ч/Б"),
    CONTRAST_COMIC("contrast_comic", "Контрастный"),
    VIVID_MANHWA("vivid", "Сочная манхва"),
    DEYELLOW("deyellow", "Отбеливание"),
    WARM_PAPER("warm_paper", "Пергамент"),
    SOFT_NIGHT("soft", "Мягкая ночь"),
    ;

    companion object {
        fun fromCode(code: String?): ScanGpuPreset = entries.firstOrNull { it.code == code } ?: OFF
    }
}

data class ScanManualAdjustments(
    val contrast: Float = 1.0f, // 0.70f .. 1.50f
    val saturation: Float = 1.0f, // 0.00f .. 1.80f
    val warmth: Float = 0.0f, // -30f .. +30f
) {
    val isIdentity: Boolean
        get() = abs(contrast - 1.0f) < 0.01f &&
            abs(saturation - 1.0f) < 0.01f &&
            abs(warmth) < 0.5f
}

object TakimiScanEnhancer {
    const val SCAN_PRESETS_MAP_KEY = "takimisu_scan_gpu_presets_v1"
    const val DEFAULT_PRESET_PREF_KEY = "takimisu_scan_default_preset_v1"
    const val MANUAL_CONTRAST_PREF_KEY = "takimisu_scan_manual_contrast_v1"
    const val MANUAL_SATURATION_PREF_KEY = "takimisu_scan_manual_saturation_v1"
    const val MANUAL_WARMTH_PREF_KEY = "takimisu_scan_manual_warmth_v1"

    const val GAP_TRIM_PREF_KEY = "takimisu_webtoon_gap_trim_v1"
    const val SEAM_TRIM_PREF_KEY = "takimisu_webtoon_seam_trim_v1"
    const val SMART_AMOLED_BW_PREF_KEY = "takimisu_scan_smart_amoled_bw_v1"
    const val SHARPEN_PREF_KEY = "takimisu_scan_sharpen_v1"
    const val MANGA_AUTOSCROLL_SPEEDS_KEY = "takimisu_manga_autoscroll_speeds_v1"
    const val CHAPTER_PROGRESS_BAR_PREF_KEY = "takimisu_reader_chapter_progress_bar_v1"

    private val pixelPipelineLock = java.util.concurrent.locks.ReentrantLock()
    private const val DIRECT_DRAWABLE_MAX_WIDTH = 4096
    private const val DIRECT_DRAWABLE_MAX_HEIGHT = 8192

    private val json = Json { ignoreUnknownKeys = true }

    private val _activeGpuPreset = MutableStateFlow(ScanGpuPreset.OFF)
    val activeGpuPreset: StateFlow<ScanGpuPreset> = _activeGpuPreset.asStateFlow()

    private val _defaultGpuPreset = MutableStateFlow(ScanGpuPreset.OFF)
    val defaultGpuPreset: StateFlow<ScanGpuPreset> = _defaultGpuPreset.asStateFlow()

    private val _manualAdjustments = MutableStateFlow(ScanManualAdjustments())
    val manualAdjustments: StateFlow<ScanManualAdjustments> = _manualAdjustments.asStateFlow()

    private val _reloadTrigger = MutableStateFlow(0)
    val reloadTrigger: StateFlow<Int> = _reloadTrigger.asStateFlow()

    private val presetsMapState = MutableStateFlow<Map<Long, ScanGpuPreset>>(emptyMap())
    private val mangaSpeedsMapState = MutableStateFlow<Map<Long, Float>>(emptyMap())

    private val stateLock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    var currentMangaId: Long = -1L
        private set

    fun requestChapterReload() {
        _reloadTrigger.update { it + 1 }
    }

    fun reloadPrefsFromStore(preferenceStore: PreferenceStore = Injekt.get()) {
        synchronized(stateLock) {
            loaded = false
            loadLocked(preferenceStore)
            _activeGpuPreset.value = if (currentMangaId > 0L) {
                presetsMapState.value[currentMangaId] ?: _defaultGpuPreset.value
            } else {
                _defaultGpuPreset.value
            }
        }
    }

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        synchronized(stateLock) {
            if (loaded) return
            loadLocked(preferenceStore)
        }
    }

    private fun finiteSetting(value: Float, fallback: Float, min: Float, max: Float): Float =
        if (value.isFinite()) value.coerceIn(min, max) else fallback

    private fun loadLocked(preferenceStore: PreferenceStore) {
        _defaultGpuPreset.value = ScanGpuPreset.fromCode(
            preferenceStore.getString(DEFAULT_PRESET_PREF_KEY, ScanGpuPreset.OFF.code).get(),
        )

        _manualAdjustments.value = ScanManualAdjustments(
            contrast = finiteSetting(preferenceStore.getFloat(MANUAL_CONTRAST_PREF_KEY, 1.0f).get(), 1.0f, 0.70f, 1.50f),
            saturation = finiteSetting(preferenceStore.getFloat(MANUAL_SATURATION_PREF_KEY, 1.0f).get(), 1.0f, 0.0f, 1.80f),
            warmth = finiteSetting(preferenceStore.getFloat(MANUAL_WARMTH_PREF_KEY, 0.0f).get(), 0.0f, -30f, 30f),
        )

        val rawPresets = preferenceStore.getString(SCAN_PRESETS_MAP_KEY, "{}").get()
        val parsedPresets: Map<String, String> = runCatching {
            json.decodeFromString<Map<String, String>>(rawPresets)
        }.getOrElse { return }
        presetsMapState.value = parsedPresets.mapNotNull { (k, v) ->
            val id = k.toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
            id to ScanGpuPreset.fromCode(v)
        }.toMap()

        val rawSpeeds = preferenceStore.getString(MANGA_AUTOSCROLL_SPEEDS_KEY, "{}").get()
        val parsedSpeeds: Map<String, Float> = runCatching {
            json.decodeFromString<Map<String, Float>>(rawSpeeds)
        }.getOrElse { return }
        mangaSpeedsMapState.value = parsedSpeeds.mapNotNull { (k, v) ->
            val id = k.toLongOrNull()?.takeIf { it > 0L } ?: return@mapNotNull null
            if (v in 0.4f..6.0f) id to v else null
        }.toMap()

        loaded = true
    }

    fun setCurrentManga(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            currentMangaId = mangaId
            _activeGpuPreset.value = presetsMapState.value[mangaId] ?: _defaultGpuPreset.value
        }
    }

    fun clearCurrentManga() {
        synchronized(stateLock) {
            currentMangaId = -1L
            _activeGpuPreset.value = _defaultGpuPreset.value
        }
    }

    fun getDefaultPreset(preferenceStore: PreferenceStore = Injekt.get()): ScanGpuPreset {
        ensureLoaded(preferenceStore)
        return _defaultGpuPreset.value
    }

    fun setDefaultPreset(preset: ScanGpuPreset, preferenceStore: PreferenceStore = Injekt.get()) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            _defaultGpuPreset.value = preset
            preferenceStore.getString(DEFAULT_PRESET_PREF_KEY, ScanGpuPreset.OFF.code).set(preset.code)
            if (currentMangaId <= 0L || !presetsMapState.value.containsKey(currentMangaId)) {
                _activeGpuPreset.value = preset
            }
        }
    }

    fun hasExplicitPresetForManga(mangaId: Long): Boolean {
        ensureLoaded()
        return mangaId > 0L && presetsMapState.value.containsKey(mangaId)
    }

    fun getPresetForManga(mangaId: Long): ScanGpuPreset {
        ensureLoaded()
        return presetsMapState.value[mangaId] ?: _defaultGpuPreset.value
    }

    fun clearPresetOverrideForManga(
        mangaId: Long,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            if (!loaded) return
            if (mangaId > 0L && presetsMapState.value.containsKey(mangaId)) {
                val updated = presetsMapState.value - mangaId
                presetsMapState.value = updated
                val serialized = json.encodeToString(updated.mapKeys { it.key.toString() }.mapValues { it.value.code })
                preferenceStore.getString(SCAN_PRESETS_MAP_KEY, "{}").set(serialized)
            }
            if (mangaId == currentMangaId || mangaId <= 0L) {
                _activeGpuPreset.value = _defaultGpuPreset.value
            }
        }
    }

    fun setPresetForManga(
        mangaId: Long,
        preset: ScanGpuPreset,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            if (!loaded) return
            if (mangaId > 0L) {
                val updated = presetsMapState.value + (mangaId to preset)
                presetsMapState.value = updated
                val serialized = json.encodeToString(updated.mapKeys { it.key.toString() }.mapValues { it.value.code })
                preferenceStore.getString(SCAN_PRESETS_MAP_KEY, "{}").set(serialized)
            }
            if (mangaId == currentMangaId || mangaId <= 0L) {
                _activeGpuPreset.value = preset
            }
        }
    }

    fun setManualAdjustments(
        contrast: Float = _manualAdjustments.value.contrast,
        saturation: Float = _manualAdjustments.value.saturation,
        warmth: Float = _manualAdjustments.value.warmth,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            val next = ScanManualAdjustments(
                contrast = finiteSetting(contrast, 1.0f, 0.70f, 1.50f),
                saturation = finiteSetting(saturation, 1.0f, 0.0f, 1.80f),
                warmth = finiteSetting(warmth, 0.0f, -30f, 30f),
            )
            _manualAdjustments.value = next
            preferenceStore.getFloat(MANUAL_CONTRAST_PREF_KEY, 1.0f).set(next.contrast)
            preferenceStore.getFloat(MANUAL_SATURATION_PREF_KEY, 1.0f).set(next.saturation)
            preferenceStore.getFloat(MANUAL_WARMTH_PREF_KEY, 0.0f).set(next.warmth)
        }
    }

    fun resetManualAdjustments(preferenceStore: PreferenceStore = Injekt.get()) {
        setManualAdjustments(1.0f, 1.0f, 0.0f, preferenceStore)
    }

    fun getAutoScrollSpeedForManga(mangaId: Long, defaultSpeed: Float): Float {
        ensureLoaded()
        return if (mangaId > 0L) mangaSpeedsMapState.value[mangaId] ?: defaultSpeed else defaultSpeed
    }

    fun setAutoScrollSpeedForManga(
        mangaId: Long,
        speed: Float,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            if (!loaded) return
            if (mangaId <= 0L || !speed.isFinite()) return
            val clamped = speed.coerceIn(0.4f, 6.0f)
            val updated = mangaSpeedsMapState.value + (mangaId to clamped)
            mangaSpeedsMapState.value = updated
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            preferenceStore.getString(MANGA_AUTOSCROLL_SPEEDS_KEY, "{}").set(serialized)
        }
    }

    // KMK -->
    internal fun readerOverrides(id: Long) = presetsMapState.value[id] to mangaSpeedsMapState.value[id]
    // KMK <--

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        synchronized(stateLock) {
            if (fromId <= 0L || toId <= 0L || fromId == toId) return false
            ensureLoaded(preferenceStore)
            if (!loaded) return false

            val oldPreset = presetsMapState.value[fromId]
            if (oldPreset != null) {
                val updated = presetsMapState.value.toMutableMap()
                if (!updated.containsKey(toId)) updated[toId] = oldPreset
                if (replace && updated[toId] == oldPreset) updated.remove(fromId)
                val serialized = json.encodeToString(updated.mapKeys { it.key.toString() }.mapValues { it.value.code })
                val pref = preferenceStore.getString(SCAN_PRESETS_MAP_KEY, "{}")
                if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) return false
                presetsMapState.value = updated
                _activeGpuPreset.value = updated[currentMangaId] ?: _defaultGpuPreset.value
            }

            val oldSpeed = mangaSpeedsMapState.value[fromId]
            if (oldSpeed != null) {
                val updated = mangaSpeedsMapState.value.toMutableMap()
                if (!updated.containsKey(toId)) updated[toId] = oldSpeed
                if (replace && updated[toId] == oldSpeed) updated.remove(fromId)
                val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
                val pref = preferenceStore.getString(MANGA_AUTOSCROLL_SPEEDS_KEY, "{}")
                if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) return false
                mangaSpeedsMapState.value = updated
            }
            return true
        }
    }

    fun exportPresets(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> {
        ensureLoaded(preferenceStore)
        return presetsMapState.value.mapKeys { it.key.toString() }.mapValues { it.value.code }
    }

    fun exportPresetsStrict(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> = synchronized(stateLock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        presetsMapState.value.mapKeys { it.key.toString() }.mapValues { it.value.code }
    }

    fun importPresets(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()) {
        importPresetsChecked(map, preferenceStore)
    }

    fun importPresetsChecked(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            if (!loaded || map.any { (key, value) -> (key.toLongOrNull() ?: 0L) <= 0L || ScanGpuPreset.entries.none { it.code == value } }) return false
            val merged = presetsMapState.value.toMutableMap()
            map.forEach { (k, v) -> merged[k.toLong()] = ScanGpuPreset.entries.first { it.code == v } }
            val serialized = json.encodeToString(merged.mapKeys { it.key.toString() }.mapValues { it.value.code })
            val pref = preferenceStore.getString(SCAN_PRESETS_MAP_KEY, "{}")
            if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) {
                loaded = false
                return false
            }
            presetsMapState.value = merged
            _activeGpuPreset.value = merged[currentMangaId] ?: _defaultGpuPreset.value
            return true
        }
    }
    fun exportSpeeds(preferenceStore: PreferenceStore = Injekt.get()): Map<String, Float> {
        ensureLoaded(preferenceStore)
        return mangaSpeedsMapState.value.mapKeys { it.key.toString() }
    }

    fun exportSpeedsStrict(preferenceStore: PreferenceStore = Injekt.get()): Map<String, Float> = synchronized(stateLock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        mangaSpeedsMapState.value.mapKeys { it.key.toString() }
    }

    fun importSpeeds(map: Map<String, Float>, preferenceStore: PreferenceStore = Injekt.get()) {
        importSpeedsChecked(map, preferenceStore)
    }

    fun importSpeedsChecked(map: Map<String, Float>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        synchronized(stateLock) {
            ensureLoaded(preferenceStore)
            if (!loaded || map.any { (key, value) -> (key.toLongOrNull() ?: 0L) <= 0L || value !in 0.4f..6.0f }) return false
            val merged = mangaSpeedsMapState.value.toMutableMap()
            map.forEach { (k, v) -> merged[k.toLong()] = v }
            val serialized = json.encodeToString(merged.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(MANGA_AUTOSCROLL_SPEEDS_KEY, "{}")
            if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) {
                loaded = false
                return false
            }
            mangaSpeedsMapState.value = merged
            return true
        }
    }
    fun buildColorMatrix(preset: ScanGpuPreset): ColorMatrix? = when (preset) {
        ScanGpuPreset.OFF -> null
        ScanGpuPreset.CRISP_BW -> ColorMatrix(
            floatArrayOf(
                1.24f, 0f, 0f, 0f, -24f,
                0f, 1.24f, 0f, 0f, -24f,
                0f, 0f, 1.24f, 0f, -24f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        ScanGpuPreset.CONTRAST_COMIC -> {
            val sat = ColorMatrix().apply { setSaturation(1.08f) }
            val contrast = ColorMatrix(
                floatArrayOf(
                    1.18f, 0f, 0f, 0f, -18f,
                    0f, 1.18f, 0f, 0f, -18f,
                    0f, 0f, 1.18f, 0f, -18f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            sat.apply { postConcat(contrast) }
        }
        ScanGpuPreset.VIVID_MANHWA -> {
            val sat = ColorMatrix().apply { setSaturation(1.22f) }
            val contrast = ColorMatrix(
                floatArrayOf(
                    1.08f, 0f, 0f, 0f, -8f,
                    0f, 1.08f, 0f, 0f, -8f,
                    0f, 0f, 1.08f, 0f, -8f,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            sat.apply { postConcat(contrast) }
        }
        ScanGpuPreset.DEYELLOW -> ColorMatrix(
            floatArrayOf(
                1.08f, 0f, 0f, 0f, -6f,
                0f, 1.11f, 0f, 0f, -4f,
                0f, 0f, 1.24f, 0f, 8f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        ScanGpuPreset.WARM_PAPER -> ColorMatrix(
            floatArrayOf(
                1.02f, 0f, 0f, 0f, 6f,
                0f, 0.96f, 0f, 0f, 2f,
                0f, 0f, 0.85f, 0f, -4f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
        ScanGpuPreset.SOFT_NIGHT -> ColorMatrix(
            floatArrayOf(
                0.86f, 0f, 0f, 0f, 6f,
                0f, 0.85f, 0f, 0f, 5f,
                0f, 0f, 0.82f, 0f, 4f,
                0f, 0f, 0f, 1f, 0f,
            ),
        )
    }

    fun buildCombinedPaint(
        grayscale: Boolean,
        invertedColors: Boolean,
        preset: ScanGpuPreset,
        manual: ScanManualAdjustments = _manualAdjustments.value,
    ): Paint? {
        if (!grayscale && !invertedColors && preset == ScanGpuPreset.OFF && manual.isIdentity) {
            return null
        }

        val combined = ColorMatrix()

        buildColorMatrix(preset)?.let { combined.postConcat(it) }

        if (!manual.isIdentity) {
            if (abs(manual.saturation - 1.0f) >= 0.01f) {
                combined.postConcat(ColorMatrix().apply { setSaturation(manual.saturation) })
            }
            if (abs(manual.contrast - 1.0f) >= 0.01f) {
                val c = manual.contrast
                val t = (-0.5f * c + 0.5f) * 255f
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            c, 0f, 0f, 0f, t,
                            0f, c, 0f, 0f, t,
                            0f, 0f, c, 0f, t,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
            }
            if (abs(manual.warmth) >= 0.5f) {
                val w = manual.warmth
                combined.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            1f, 0f, 0f, 0f, w * 0.7f,
                            0f, 1f, 0f, 0f, w * 0.2f,
                            0f, 0f, 1f, 0f, -w * 0.8f,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
            }
        }

        if (grayscale) {
            combined.postConcat(ColorMatrix().apply { setSaturation(0f) })
        }

        if (invertedColors) {
            combined.postConcat(
                ColorMatrix(
                    floatArrayOf(
                        -1f, 0f, 0f, 0f, 255f,
                        0f, -1f, 0f, 0f, 255f,
                        0f, 0f, -1f, 0f, 255f,
                        0f, 0f, 0f, 1f, 0f,
                    ),
                ),
            )
        }

        return Paint().apply {
            colorFilter = ColorMatrixColorFilter(combined)
        }
    }

    /**
     * Direct BitmapDrawable return path: skips PNG encode/decode whenever
     * bitmap dimensions safely fit GPU texture limits.
     */
    fun processImageForDisplay(
        resources: Resources,
        imageSource: BufferedSource,
        isWebtoon: Boolean,
        preferenceStore: PreferenceStore = Injekt.get(),
        skipAnimatedCheck: Boolean = false,
        onFinalBitmap: ((Bitmap) -> Unit)? = null,
        checkActive: () -> Unit = {},
    ): Any {
        val modifiedBmp = runPixelPipeline(
            imageSource = imageSource,
            isWebtoon = isWebtoon,
            preferenceStore = preferenceStore,
            skipAnimatedCheck = skipAnimatedCheck,
            onFinalBitmap = onFinalBitmap,
            checkActive = checkActive,
        ) ?: return imageSource

        // KMK -->
        if (modifiedBmp.width > DIRECT_DRAWABLE_MAX_WIDTH || modifiedBmp.height > DIRECT_DRAWABLE_MAX_HEIGHT) {
            return encodeOrOriginal(modifiedBmp, imageSource, checkActive)
        }
        return try {
            checkActive()
            val drawable = BitmapDrawable(resources, modifiedBmp)
            runCatching { imageSource.close() }
            drawable
        } catch (e: Throwable) {
            modifiedBmp.recycle()
            if (e is CancellationException || (e !is Exception && e !is OutOfMemoryError)) throw e
            imageSource
        }
    }

    fun processImageSource(
        imageSource: BufferedSource,
        isWebtoon: Boolean,
        preferenceStore: PreferenceStore = Injekt.get(),
        checkActive: () -> Unit = {},
    ): BufferedSource {
        val modifiedBmp = runPixelPipeline(imageSource, isWebtoon, preferenceStore, checkActive = checkActive)
            ?: return imageSource

        return encodeOrOriginal(modifiedBmp, imageSource, checkActive)
    }

    private fun encodeOrOriginal(bitmap: Bitmap, original: BufferedSource, checkActive: () -> Unit): BufferedSource {
        return try {
            checkActive()
            val out = Buffer()
            val encoded = bitmap.compress(Bitmap.CompressFormat.PNG, 100, out.outputStream())
            checkActive()
            if (!encoded) return original
            runCatching { original.close() }
            out
        } catch (e: Throwable) {
            if (e is CancellationException || (e !is Exception && e !is OutOfMemoryError)) throw e
            original
        } finally {
            bitmap.recycle()
        }
    }
    // KMK <--

    private fun runPixelPipeline(
        imageSource: BufferedSource,
        isWebtoon: Boolean,
        preferenceStore: PreferenceStore,
        skipAnimatedCheck: Boolean = false,
        onFinalBitmap: ((Bitmap) -> Unit)? = null,
        checkActive: () -> Unit = {},
    ): Bitmap? {
        val gapTrim = isWebtoon && preferenceStore.getBoolean(GAP_TRIM_PREF_KEY, false).get()
        val seamTrim = isWebtoon && preferenceStore.getBoolean(SEAM_TRIM_PREF_KEY, false).get()
        val smartAmoled = preferenceStore.getBoolean(SMART_AMOLED_BW_PREF_KEY, false).get()
        val sharpen = preferenceStore.getBoolean(SHARPEN_PREF_KEY, false).get()

        if (!gapTrim && !seamTrim && !smartAmoled && !sharpen) {
            return null
        }

        // KMK -->
        checkActive()
        if (!skipAnimatedCheck) {
            val animated = try {
                ImageUtil.isAnimatedAndSupported(imageSource)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                return null // An unclassified stream must not be flattened to its first frame.
            }
            if (animated) return null
        }
        checkActive()
        // KMK <--
        if (!pixelPipelineLock.tryLock()) return null
        var currentBmp: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            imageSource.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
            val w = bounds.outWidth
            val h = bounds.outHeight
            // Allow for two ARGB bitmaps plus decoder, working buffers and displayed pages.
            val pixelBudget = (Runtime.getRuntime().maxMemory() / 32L).coerceAtMost(12_000_000L)
            if (w <= 0 || h <= 0 || w > 8192 || h > 32768 || w.toLong() * h.toLong() > pixelBudget) {
                return null
            }

            // KMK -->
            // The integer kernels assume 8-bit sRGB. Preserve wide-gamut pages and HDR gain maps.
            if (bounds.outColorSpace?.isSrgb == false) return null
            if (!gapTrim && !seamTrim && !smartAmoled && !canSharpen(w, h)) return null
            checkActive()
            // KMK <--
            val opts = BitmapFactory.Options().apply {
                inMutable = true
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            var bmp = imageSource.peek().inputStream().use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return null
            currentBmp = bmp
            checkActive()

            // KMK -->
            if (bmp.hasGainmap() || bmp.colorSpace?.isSrgb == false) {
                bmp.recycle()
                currentBmp = null
                return null
            }
            // KMK <--
            var modified = false

            if (seamTrim && bmp.height > 40) {
                val trimmed = trimArtifactSeams(bmp)
                if (trimmed !== bmp) {
                    bmp.recycle()
                    bmp = trimmed
                    currentBmp = bmp
                    modified = true
                }
            }

            if (gapTrim && bmp.height > 180) {
                val collapsed = collapseWebtoonGaps(bmp, checkActive)
                if (collapsed !== bmp) {
                    bmp.recycle()
                    bmp = collapsed
                    currentBmp = bmp
                    modified = true
                }
            }

            if (smartAmoled && !bmp.hasAlpha() && isGrayscalePage(bmp)) {
                applySmartAmoledBw(bmp, checkActive)
                modified = true
            }

            // KMK -->
            if (sharpen && !bmp.hasAlpha() && canSharpen(bmp.width, bmp.height)) {
                applyLightSharpenStreaming(bmp, checkActive)
                modified = true
            }
            // KMK <--

            checkActive()
            if (!modified) {
                bmp.recycle()
                currentBmp = null
                return null
            }
            onFinalBitmap?.invoke(bmp)
            currentBmp = null
            bmp
        } catch (e: Throwable) {
            currentBmp?.let { if (!it.isRecycled) it.recycle() }
            if (e is CancellationException) throw e
            if (e !is Exception && e !is OutOfMemoryError) throw e
            null
        } finally {
            pixelPipelineLock.unlock()
        }
    }

    private fun isRowUniform(pixels: IntArray, width: Int, row: Int, tolerance: Int): Int? {
        val base = row * width
        val step = 1
        val first = pixels[base]
        val r0 = Color.red(first)
        val g0 = Color.green(first)
        val b0 = Color.blue(first)
        val chroma = max(r0, max(g0, b0)) - min(r0, min(g0, b0))
        if (Color.alpha(first) != 255 || chroma > 8) return null

        var x = step
        while (x < width) {
            val c = pixels[base + x]
            if (Color.alpha(c) != 255 || abs(Color.red(c) - r0) > tolerance ||
                abs(Color.green(c) - g0) > tolerance ||
                abs(Color.blue(c) - b0) > tolerance
            ) {
                return null
            }
            x += step
        }
        return (r0 + g0 + b0) / 3
    }

    private fun trimArtifactSeams(bmp: Bitmap): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val band = min(6, h / 8)
        if (band < 2) return bmp

        val topPixels = IntArray(w * band)
        bmp.getPixels(topPixels, 0, w, 0, 0, w, band)
        var topCut = 0
        val topRef = isRowUniform(topPixels, w, band - 1, 18)
        for (r in 0 until min(3, band - 1)) {
            val lum = isRowUniform(topPixels, w, r, 16)
            if (lum != null && topRef != null && abs(lum - topRef) > 45) {
                topCut = r + 1
            } else {
                break
            }
        }

        val botPixels = IntArray(w * band)
        bmp.getPixels(botPixels, 0, w, 0, h - band, w, band)
        var botCut = 0
        val botRef = isRowUniform(botPixels, w, 0, 18)
        for (r in (band - 1) downTo max(1, band - 3)) {
            val lum = isRowUniform(botPixels, w, r, 16)
            if (lum != null && botRef != null && abs(lum - botRef) > 45) {
                botCut = band - r
            } else {
                break
            }
        }

        val newH = h - topCut - botCut
        if ((topCut == 0 && botCut == 0) || newH < 24) return bmp
        val result = Bitmap.createBitmap(w, newH, Bitmap.Config.ARGB_8888)
        try {
            Canvas(result).drawBitmap(bmp, Rect(0, topCut, w, h - botCut), Rect(0, 0, w, newH), null)
            // KMK --> The canvas is fully covered. Preserve eligibility for opaque-only filters.
            result.setHasAlpha(bmp.hasAlpha())
            // KMK <--
            return result
        } catch (e: Throwable) {
            result.recycle()
            throw e
        }
    }

    private fun collapseWebtoonGaps(bmp: Bitmap, checkActive: () -> Unit): Bitmap {
        val w = bmp.width
        val h = bmp.height
        val minMiddleGapPx = 110
        val keepMiddleGapPx = 28
        val minEdgeGapPx = 60
        val keepEdgeGapPx = 14

        val scanStartX = 0
        val scanEndX = w
        val sampleStepX = 1
        val chunkRows = 64
        val chunkBuf = IntArray(w * chunkRows)
        val rowUniformRgb = IntArray(h) { -1 }
        var cy = 0
        while (cy < h) {
            checkActive()
            val rows = min(chunkRows, h - cy)
            bmp.getPixels(chunkBuf, 0, w, 0, cy, w, rows)
            for (r in 0 until rows) {
                val rowOff = r * w
                val ref = chunkBuf[rowOff + scanStartX]
                val r0 = (ref shr 16) and 0xFF
                val g0 = (ref shr 8) and 0xFF
                val b0 = ref and 0xFF

                val neutral = max(r0, max(g0, b0)) - min(r0, min(g0, b0)) <= 6
                val blank = (r0 >= 248 && g0 >= 248 && b0 >= 248) || (r0 <= 7 && g0 <= 7 && b0 <= 7)
                var ok = neutral && blank && Color.alpha(ref) == 255
                var x = scanStartX + sampleStepX
                while (ok && x < scanEndX) {
                    val c = chunkBuf[rowOff + x]
                    if (Color.alpha(c) != 255 || abs(((c shr 16) and 0xFF) - r0) > 4 ||
                        abs(((c shr 8) and 0xFF) - g0) > 4 ||
                        abs((c and 0xFF) - b0) > 4
                    ) {
                        ok = false
                        break
                    }
                    x += sampleStepX
                }
                if (ok) {
                    rowUniformRgb[cy + r] = (r0 shl 16) or (g0 shl 8) or b0
                }
            }
            cy += rows
        }

        val keepSegments = ArrayList<IntRange>()
        var y = 0
        var savedPx = 0
        while (y < h) {
            val rgb = rowUniformRgb[y]
            if (rgb >= 0) {
                val r0 = (rgb shr 16) and 0xFF
                val g0 = (rgb shr 8) and 0xFF
                val b0 = rgb and 0xFF
                var end = y + 1
                while (end < h && rowUniformRgb[end] >= 0) {
                    val c = rowUniformRgb[end]
                    if (abs(((c shr 16) and 0xFF) - r0) > 16 ||
                        abs(((c shr 8) and 0xFF) - g0) > 16 ||
                        abs((c and 0xFF) - b0) > 16
                    ) {
                        break
                    }
                    end++
                }
                val runLen = end - y
                val isTopEdge = y == 0
                val isBottomEdge = end == h

                when {
                    (isTopEdge || isBottomEdge) && runLen >= minEdgeGapPx && runLen < h -> {
                        if (isTopEdge) {
                            keepSegments.add((end - keepEdgeGapPx) until end)
                        } else {
                            keepSegments.add(y until (y + keepEdgeGapPx))
                        }
                        savedPx += (runLen - keepEdgeGapPx)
                    }
                    !isTopEdge && !isBottomEdge && runLen >= minMiddleGapPx -> {
                        val halfKeep = keepMiddleGapPx / 2
                        keepSegments.add(y until (y + halfKeep))
                        keepSegments.add((end - (keepMiddleGapPx - halfKeep)) until end)
                        savedPx += (runLen - keepMiddleGapPx)
                    }
                    else -> {
                        keepSegments.add(y until end)
                    }
                }
                y = end
            } else {
                var end = y + 1
                while (end < h && rowUniformRgb[end] < 0) {
                    end++
                }
                keepSegments.add(y until end)
                y = end
            }
        }

        if (savedPx < 40 || savedPx > h / 3 || (h - savedPx) < 32) return bmp
        val newH = h - savedPx
        val result = Bitmap.createBitmap(w, newH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(result)
            var dstY = 0
            for (seg in keepSegments) {
                checkActive()
                val segH = seg.last - seg.first + 1
                if (segH <= 0) continue
                val srcRect = Rect(0, seg.first, w, seg.last + 1)
                val dstRect = Rect(0, dstY, w, dstY + segH)
                canvas.drawBitmap(bmp, srcRect, dstRect, null)
                dstY += segH
            }
            // KMK --> The canvas is fully covered. Preserve eligibility for opaque-only filters.
            result.setHasAlpha(bmp.hasAlpha())
            // KMK <--
            return result
        } catch (e: Throwable) {
            result.recycle()
            throw e
        }
    }

    private fun isGrayscalePage(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = (h / 48).coerceAtLeast(1)
        val row = IntArray(w)
        var sampled = 0
        var colored = 0
        var y = 0
        while (y < h) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            var x = 0
            while (x < w) {
                val c = row[x]
                val r = Color.red(c)
                val g = Color.green(c)
                val b = Color.blue(c)
                val diff = max(r, max(g, b)) - min(r, min(g, b))
                sampled++
                if (diff > 28) colored++
                x += stepX
            }
            y += stepY
        }
        if (sampled == 0) return false
        return (colored.toDouble() / sampled.toDouble()) < 0.055
    }

    private fun applySmartAmoledBw(bmp: Bitmap, checkActive: () -> Unit) {
        val w = bmp.width
        val h = bmp.height
        // KMK -->
        // Batch JNI crossings within the same cancellation interval. Bound scratch space to 64 KiB.
        val block = minOf(h, 64, 16384 / w)
        val row = IntArray(w * block)
        for (y in 0 until h step block) {
            checkActive()
            val count = minOf(block, h - y)
            bmp.getPixels(row, 0, w, 0, y, w, count)
            for (x in 0 until w * count) {
                // KMK <--
                val c = row[x]
                val lum = (Color.red(c) * 77 + Color.green(c) * 150 + Color.blue(c) * 29) shr 8
                val inv = 255 - lum
                val mapped = when {
                    inv < 18 -> 0
                    inv > 235 -> 228
                    else -> ((inv - 18) * 228 / 217).coerceIn(0, 228)
                }
                row[x] = (c and 0xFF000000.toInt()) or (mapped shl 16) or (mapped shl 8) or mapped
            }
            // KMK -->
            bmp.setPixels(row, 0, w, 0, y, w, count)
            // KMK <--
        }
    }

    // KMK -->
    private fun canSharpen(width: Int, height: Int) = width in 120..3000 && height in 4..20000

    /** Use the same 64-row kernel in the reader and the instrumentation comparison. */
    internal fun applyLightSharpenStreaming(bmp: Bitmap, checkActive: () -> Unit) {
        // KMK <--
        val w = bmp.width
        val h = bmp.height
        if (w < 4 || h < 4) return

        val chunkRows = 64
        val inBuf = IntArray(w * (chunkRows + 2))
        val outBuf = IntArray(w * chunkRows)
        val topOverlap = IntArray(w)
        bmp.getPixels(topOverlap, 0, w, 0, 0, w, 1)

        var yStart = 1
        while (yStart < h - 1) {
            checkActive()
            val rows = min(chunkRows, (h - 1) - yStart)
            System.arraycopy(topOverlap, 0, inBuf, 0, w)
            bmp.getPixels(inBuf, w, w, 0, yStart, w, rows + 1)
            System.arraycopy(inBuf, rows * w, topOverlap, 0, w)

            for (r in 0 until rows) {
                val prevOff = r * w
                val currOff = (r + 1) * w
                val nextOff = (r + 2) * w
                val outOff = r * w

                outBuf[outOff] = inBuf[currOff]
                outBuf[outOff + w - 1] = inBuf[currOff + w - 1]

                for (x in 1 until w - 1) {
                    val c = inBuf[currOff + x]
                    val u = inBuf[prevOff + x]
                    val d = inBuf[nextOff + x]
                    val l = inBuf[currOff + x - 1]
                    val ri = inBuf[currOff + x + 1]
                    if (c == u && c == d && c == l && c == ri) {
                        outBuf[outOff + x] = c
                        continue
                    }
                    val rr = (((c shr 16) and 0xFF) * 36 - (((u shr 16) and 0xFF) + ((d shr 16) and 0xFF) + ((l shr 16) and 0xFF) + ((ri shr 16) and 0xFF)) * 5 + 8) shr 4
                    val gg = (((c shr 8) and 0xFF) * 36 - (((u shr 8) and 0xFF) + ((d shr 8) and 0xFF) + ((l shr 8) and 0xFF) + ((ri shr 8) and 0xFF)) * 5 + 8) shr 4
                    val bb = ((c and 0xFF) * 36 - ((u and 0xFF) + (d and 0xFF) + (l and 0xFF) + (ri and 0xFF)) * 5 + 8) shr 4

                    val cr = if (rr < 0) {
                        0
                    } else if (rr > 255) {
                        255
                    } else {
                        rr
                    }
                    val cg = if (gg < 0) {
                        0
                    } else if (gg > 255) {
                        255
                    } else {
                        gg
                    }
                    val cb = if (bb < 0) {
                        0
                    } else if (bb > 255) {
                        255
                    } else {
                        bb
                    }
                    outBuf[outOff + x] = (c and 0xFF000000.toInt()) or (cr shl 16) or (cg shl 8) or cb
                }
            }
            bmp.setPixels(outBuf, 0, w, 0, yStart, w, rows)
            yStart += rows
        }
    }
}
