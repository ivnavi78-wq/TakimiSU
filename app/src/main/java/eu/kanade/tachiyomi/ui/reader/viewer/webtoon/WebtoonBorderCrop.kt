package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

// KMK -->
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import kotlinx.coroutines.CancellationException
import okio.BufferedSource

/**
 * A continuous strip is often cut across artwork. Cropping one slice and scaling it back to
 * fit the screen would change the scale of that artwork halfway down the panel.
 */
internal object WebtoonBorderCrop {
    private const val EDGE_ROWS = 4
    private const val MAX_WIDTH = 8192
    private const val MAX_HEIGHT = 32768

    /** Probe only the displayed stream, off the main thread. Never open an adjacent page. */
    fun canCrop(source: BufferedSource, checkActive: () -> Unit): Boolean {
        checkActive()
        return try {
            source.peek().inputStream().use { stream ->
                val decoder = BitmapRegionDecoder.newInstance(stream) ?: return false
                try {
                    val width = decoder.width
                    val height = decoder.height
                    if (width !in 1..MAX_WIDTH || height !in EDGE_ROWS * 2 + 1..MAX_HEIGHT) return false
                    val pixels = IntArray(width * EDGE_ROWS)
                    fun blankAt(top: Int): Boolean {
                        checkActive()
                        val band = decoder.decodeRegion(Rect(0, top, width, top + EDGE_ROWS), null) ?: return false
                        try {
                            band.getPixels(pixels, 0, width, 0, 0, width, EDGE_ROWS)
                        } finally {
                            band.recycle()
                        }
                        return isMargin(pixels)
                    }
                    blankAt(0) && blankAt(height - EDGE_ROWS)
                } finally {
                    decoder.recycle()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unsupported formats must still reach the actual reader decoder.
            false
        } catch (_: OutOfMemoryError) {
            false
        }
    }

    /** A single ink mark on either cut is enough to preserve the page's original width. */
    internal fun isMargin(pixels: IntArray): Boolean {
        if (pixels.isEmpty()) return false
        val white = (pixels[0] and 0xff) > 127
        for (argb in pixels) {
            if (argb ushr 24 != 255) return false
            val red = argb ushr 16 and 255
            val green = argb ushr 8 and 255
            val blue = argb and 255
            if (white) {
                if (minOf(red, green, blue) < 244) return false
            } else if (maxOf(red, green, blue) > 11) {
                return false
            }
        }
        return true
    }
}
// KMK <--
