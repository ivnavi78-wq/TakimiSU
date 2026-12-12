package eu.kanade.tachiyomi.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okio.buffer
import okio.source
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.InputStream
import kotlin.math.abs

// KMK -->
object TakimiTextCruiseControl {
    const val ENABLED_PREF_KEY = "takimisu_autoscroll_text_cruise_v1"
    const val STRENGTH_PREF_KEY = "takimisu_autoscroll_text_cruise_strength_v1"

    private val lock = Any()

    @Volatile
    private var loaded = false

    @Volatile
    private var strengthLevel = 1

    private val _enabled = MutableStateFlow(false)
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _liveMultiplier = MutableStateFlow(1.0f)
    val liveMultiplier: StateFlow<Float> = _liveMultiplier.asStateFlow()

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
        strengthLevel = st
        _enabled.value = en
        loaded = true
    }

    fun isEnabled(): Boolean = _enabled.value

    fun onEnabledChanged(value: Boolean) {
        synchronized(lock) {
            loaded = true
            _enabled.value = value
            if (!value) {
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
        if (clamped == 1f || abs(_liveMultiplier.value - clamped) >= 0.04f) {
            _liveMultiplier.value = clamped
        }
    }

    fun resetLiveMultiplier() {
        if (_liveMultiplier.value != 1.0f) {
            _liveMultiplier.value = 1.0f
        }
    }

    fun densityToSpeedMultiplier(density: Float): Float = TextDensity.multiplier(density, strengthLevel)
}

/** Owned by one displayed image. A rebind or retry never reuses the profile of its predecessor. */
internal class CruisePage(private var profile: FloatArray? = null) {
    private var analysis: Job? = null

    fun cancel() {
        analysis?.cancel()
    }

    fun sample(scope: CoroutineScope, stream: () -> InputStream, top: Float, bottom: Float): Float {
        profile?.let { return TextDensity.inStrip(it, top, bottom) }
        if (analysis?.isActive != true) {
            analysis = scope.launch {
                profile = withContext(decoder) {
                    val context = currentCoroutineContext()
                    optionalProfile {
                        stream().source().buffer().use { src ->
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            src.peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
                            context.ensureActive()
                            val w = bounds.outWidth
                            val h = bounds.outHeight
                            if (w < 48 || h < 48) return@optionalProfile FloatArray(0)
                            var sample = 1
                            while (w / sample >= 720 || (w.toLong() / sample) * (h / sample) > 4_000_000L) {
                                sample *= 2
                            }
                            val options = BitmapFactory.Options().apply {
                                inSampleSize = sample
                                inPreferredConfig = Bitmap.Config.RGB_565
                            }
                            // Consume our own stream. Peeking the payload would retain all encoded bytes.
                            val bmp = BitmapFactory.decodeStream(src.inputStream(), null, options)
                                ?: return@optionalProfile FloatArray(0)
                            try {
                                readBitmap(bmp) { context.ensureActive() }
                            } finally {
                                bmp.recycle()
                            }
                        }
                    }
                }
            }
        }
        return 0f
    }

    companion object {
        private val decoder = Dispatchers.IO.limitedParallelism(1)

        private inline fun optionalProfile(read: () -> FloatArray): FloatArray = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // An unsupported image should neither block reading nor be retried on every frame.
            FloatArray(0)
        } catch (_: OutOfMemoryError) {
            FloatArray(0)
        }

        fun fromRenderedBitmap(bitmap: Bitmap, checkActive: () -> Unit): FloatArray =
            optionalProfile { readBitmap(bitmap, checkActive) }

        private fun readBitmap(bitmap: Bitmap, checkActive: () -> Unit): FloatArray {
            val width = bitmap.width
            return TextDensity.profile(width, bitmap.height) { y, row ->
                checkActive()
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
            }
        }
    }
}
// KMK <--
