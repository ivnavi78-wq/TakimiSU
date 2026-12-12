package eu.kanade.tachiyomi.ui.reader

import kotlin.math.abs

// KMK -->
/** A small vertical profile, in image coordinates. No bitmap or stream survives this pass. */
internal object TextDensity {
    private const val WIDTH = 360
    private const val MAX_ROWS = 2048
    private const val WINDOW = 48

    fun profile(width: Int, height: Int, readRow: (Int, IntArray) -> Unit): FloatArray {
        if (width < WINDOW || height < 48) return FloatArray(0)
        val columns = minOf(width, WIDTH)
        val step = maxOf(1, width / 220, (height + MAX_ROWS - 1) / MAX_ROWS)
        val offset = (width / 140).coerceAtLeast(1)
        val bands = (height.toLong() * 12 / width).toInt().coerceIn(8, 384)
        val counts = IntArray(bands)
        val hits = IntArray(bands)
        val weights = FloatArray(bands)
        val pixels = IntArray(width)
        val luma = IntArray(columns)
        val below = IntArray(columns)
        val saturation = IntArray(columns)

        fun sample(y: Int, row: IntArray, color: Boolean) {
            readRow(y, pixels)
            for (i in 0 until columns) {
                val start = i * width / columns
                val end = (i + 1) * width / columns
                var sum = 0
                var chroma = 0
                for (x in start until end) {
                    val pixel = pixels[x]
                    val r = (pixel shr 16) and 255
                    val g = (pixel shr 8) and 255
                    val b = pixel and 255
                    sum += (r * 77 + g * 150 + b * 29) shr 8
                    if (color) chroma += maxOf(r, g, b) - minOf(r, g, b)
                }
                row[i] = sum / (end - start)
                if (color) saturation[i] = chroma / (end - start)
            }
        }

        // One bit per overlapping window (at most ten). A caption needs a gap above
        // and below it, even if the rest of the page is filled with motion lines.
        val stride = WINDOW * 3 / 4
        val lineHeight = maxOf(3, width / 30 / step)
        val strokes = IntArray(1 + (height - 1) / step)
        val paper = IntArray(strokes.size)
        for (i in strokes.indices) {
            val y = i * step
            sample(y, luma, true)
            sample(minOf(y + offset, height - 1), below, false)
            var start = 0
            var mask = 1
            while (true) {
                when (classify(start, luma, below, saturation)) {
                    Window.PAPER -> paper[i] = paper[i] or mask
                    Window.STROKES -> strokes[i] = strokes[i] or mask
                    Window.OTHER -> Unit
                }
                if (start + WINDOW == columns) break
                start = minOf(start + stride, columns - WINDOW)
                mask = mask shl 1
            }
            // A row without any letter candidates separates lines across the page.
            if (strokes[i] == 0) paper[i] = -1
        }
        for (i in strokes.indices) {
            val band = (i.toLong() * step * bands / height).toInt()
            counts[band]++
            if (strokes[i] == 0) continue
            var above = 0
            var underneath = 0
            for (j in 1..lineHeight) {
                above = above or if (i >= j) paper[i - j] else -1
                underneath = underneath or if (i + j < paper.size) paper[i + j] else -1
                if ((strokes[i] and above and underneath) == strokes[i]) break
            }
            val visible = strokes[i] and above and underneath
            if (visible != 0) {
                hits[band]++
                weights[band] += if (visible.countOneBits() == 1) 0.65f else 1f
            }
        }
        val raw = FloatArray(bands) { i ->
            // A small caption may straddle the boundary between two profile bands.
            val neighbour = (i > 0 && hits[i - 1] > 0) || (i < hits.lastIndex && hits[i + 1] > 0)
            val supported = hits[i] >= 2 || (hits[i] == 1 && neighbour)
            if (supported) (weights[i] / (counts[i] * 0.45f)).coerceAtMost(1f) else 0f
        }
        return FloatArray(bands) { i ->
            0.15f * raw[maxOf(0, i - 1)] + 0.65f * raw[i] + 0.20f * raw[minOf(i + 1, raw.lastIndex)]
        }
    }

    private enum class Window { PAPER, STROKES, OTHER }

    private fun classify(start: Int, row: IntArray, below: IntArray, chroma: IntArray): Window {
        var light = 0
        var dark = 255
        var edges = 0
        var brighter = 0
        var darker = 0
        var previousDirection = 0
        for (x in start until start + WINDOW) {
            val value = row[x]
            light = maxOf(light, value)
            dark = minOf(dark, value)
            val change = value - below[x]
            if (change >= 35) brighter++
            if (change <= -35) darker++
            if (x == start) continue
            val delta = value - row[x - 1]
            if (abs(delta) < 38) continue
            val direction = if (delta > 0) 1 else -1
            if (direction != previousDirection) edges++
            previousDirection = direction
        }
        if (light - dark < 60) return Window.PAPER
        // A row of parallel lines changes in one direction at its top and bottom.
        if (edges !in 6..30 || brighter == 0 || darker == 0 || brighter + darker < 3 || light - dark < 86) return Window.OTHER

        // JPEG spreads background colour into small letters. Compare the average chroma
        // of the strokes with that of the paper instead of requiring each pixel to be grey.
        var brightPixels = 0
        var darkPixels = 0
        var brightChroma = 0
        var darkChroma = 0
        var darkInk = 0
        var lightInk = 0
        var darkInkChroma = 0
        var lightInkChroma = 0
        for (x in start until start + WINDOW) {
            val value = row[x]
            if (value >= light - 22) {
                brightPixels++
                brightChroma += chroma[x]
            }
            if (value <= dark + 22) {
                darkPixels++
                darkChroma += chroma[x]
            }
            if (value < light - 64) {
                darkInk++
                darkInkChroma += chroma[x]
            }
            if (value > dark + 64) {
                lightInk++
                lightInkChroma += chroma[x]
            }
        }
        val darkOnLight = brightPixels >= WINDOW / 3 && darkInk >= 4 &&
            darkInkChroma / darkInk <= minOf(125, brightChroma / brightPixels + 28)
        val lightOnDark = darkPixels >= WINDOW / 3 && lightInk >= 4 &&
            lightInkChroma / lightInk <= minOf(125, darkChroma / darkPixels + 28)
        return if (darkOnLight || lightOnDark) Window.STROKES else Window.OTHER
    }

    /** Sample the whole reading strip, even when a short page lies between two longer pages. */
    fun inStrip(profile: FloatArray, top: Float, bottom: Float): Float {
        if (profile.isEmpty() || bottom <= 0f || top >= 1f || bottom <= top) return 0f
        val first = (top.coerceAtLeast(0f) * profile.size).toInt()
        val last = (bottom.coerceAtMost(1f) * profile.size).toInt().coerceAtMost(profile.lastIndex)
        var peak = 0f
        for (i in first..last) peak = maxOf(peak, profile[i])
        return peak
    }

    fun multiplier(density: Float, strength: Int): Float {
        val minimum = when (strength) {
            0 -> 0.70f
            2 -> 0.38f
            else -> 0.52f
        }
        val weight = ((density - 0.18f) / 0.42f).coerceIn(0f, 1f)
        return 1f - (1f - minimum) * weight
    }
}
// KMK <--
