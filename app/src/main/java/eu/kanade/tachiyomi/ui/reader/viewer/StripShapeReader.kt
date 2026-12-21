package eu.kanade.tachiyomi.ui.reader.viewer

// KMK -->
import android.graphics.BitmapFactory
import eu.kanade.tachiyomi.ui.reader.setting.StripShape
import kotlinx.coroutines.CancellationException
import okio.BufferedSource
import tachiyomi.core.common.util.system.ImageUtil

/** Inspect the buffered file on IO, before cropping, splitting, joining or scaling. */
internal fun BufferedSource.readStripShape(kind: ImageUtil.PageKind = ImageUtil.pageKind(this)): StripShape? {
    if (kind != ImageUtil.PageKind.STATIC) return null
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth < 1 || bounds.outHeight < 1) null else StripShape.from(bounds.outWidth, bounds.outHeight)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
// KMK <--
