package eu.kanade.tachiyomi.ui.reader

import kotlin.math.exp

// KMK -->
/** All timing is measured in monotonic time. Frame rate changes must not change reading speed. */
internal class ReaderMotion {
    private var lastFrame = Long.MIN_VALUE
    private var sampleAt = 0L
    private var publishAt = 0L
    private var fractionalPixels = 0f
    private var target = 1f
    var multiplier = 1f
        private set

    fun pause() {
        lastFrame = Long.MIN_VALUE
        fractionalPixels = 0f
        sampleAt = 0L
    }

    fun needsDensity(frameNanos: Long): Boolean = frameNanos >= sampleAt

    fun setTarget(frameNanos: Long, value: Float) {
        target = value
        sampleAt = frameNanos + 80_000_000L
    }

    fun publishDue(frameNanos: Long): Boolean {
        if (frameNanos < publishAt) return false
        publishAt = frameNanos + 250_000_000L
        return true
    }

    fun advance(frameNanos: Long, pixelsPerSecond: Float): Int {
        val previous = lastFrame
        lastFrame = frameNanos
        if (previous == Long.MIN_VALUE) return 0
        // Allow 24/30 Hz draws, without catching up a stalled UI with a large jump.
        val dt = (frameNanos - previous).coerceIn(0L, 50_000_000L) / 1_000_000_000f
        if (target != multiplier) {
            val k = if (target < multiplier) 6.5f else 3f
            multiplier += (target - multiplier) * (1f - exp(-k * dt))
            if (kotlin.math.abs(multiplier - target) < 0.001f) multiplier = target
        }
        fractionalPixels += pixelsPerSecond * multiplier * dt
        val distance = fractionalPixels.toInt()
        fractionalPixels -= distance
        return distance
    }
}

/** Inverse of RecyclerView scale about its pivot followed by translation in the parent. */
internal fun contentY(screenY: Float, viewY: Float, pivotY: Float, scale: Float): Float =
    pivotY + (screenY - viewY - pivotY) / scale
// KMK <--
