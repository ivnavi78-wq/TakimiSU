package eu.kanade.tachiyomi.data.coil

import android.app.Application
import android.graphics.Bitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.DecodeUtils
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.request.bitmapConfig
import com.hippo.unifile.UniFile
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import mihon.core.archive.CbzCrypto
import mihon.core.archive.CbzCrypto.getCoverStream
import mihon.core.archive.archiveReader
import okio.BufferedSource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.decoder.ImageDecoder
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.BufferedInputStream

/**
 * A [Decoder] that uses built-in [ImageDecoder] to decode images that is not supported by the system.
 */
class TachiyomiImageDecoder(private val resources: ImageSource, private val options: Options) : Decoder {
    private val context = Injekt.get<Application>()

    override suspend fun decode(): DecodeResult {
        // SY -->
        var coverStream: BufferedInputStream? = null
        if (resources.sourceOrNull()?.peek()?.use { CbzCrypto.detectCoverImageArchive(it.inputStream()) } == true) {
            if (resources.source().peek().use { ImageUtil.findImageType(it.inputStream()) == null }) {
                coverStream = UniFile.fromFile(resources.file().toFile())
                    ?.archiveReader(context = context)
                    ?.use { it.getCoverStream() }
            }
        }
        // KMK -->
        val decoder = if (coverStream != null) {
            coverStream.use { ImageDecoder.newInstance(it, options.cropBorders, displayProfile) }
        } else {
            resources.sourceOrNull()?.use {
                ImageDecoder.newInstance(it.inputStream(), options.cropBorders, displayProfile)
            }
        }
        checkNotNull(decoder) { "Failed to initialize decoder" }
        val sampleSize: Int
        val decoded = try {
            val width = decoder.width
            val height = decoder.height
            check(width > 0 && height > 0) { "Invalid decoder dimensions" }
            sampleSize = DecodeUtils.calculateInSampleSize(
                srcWidth = width,
                srcHeight = height,
                dstWidth = options.size.widthPx(options.scale) { width },
                dstHeight = options.size.heightPx(options.scale) { height },
                scale = options.scale,
            )
            decoder.decode(sampleSize = sampleSize)
        } finally {
            decoder.recycle()
        }
        // KMK <--
        // SY <--

        var bitmap = checkNotNull(decoded) { "Failed to decode image" }

        // KMK -->
        try {
            currentCoroutineContext().ensureActive()
            if (options.bitmapConfig == Bitmap.Config.HARDWARE && ImageUtil.canUseHardwareBitmap(bitmap)) {
                bitmap.copy(Bitmap.Config.HARDWARE, false)?.let { hardwareBitmap ->
                    bitmap.recycle()
                    bitmap = hardwareBitmap
                }
            }
            currentCoroutineContext().ensureActive()
            return DecodeResult(image = bitmap.asImage(), isSampled = sampleSize > 1)
        } catch (e: Throwable) {
            bitmap.recycle()
            throw e
        }
        // KMK <--
    }

    class Factory : Decoder.Factory {

        override fun create(result: SourceFetchResult, options: Options, imageLoader: ImageLoader): Decoder? {
            return if (options.customDecoder || isApplicable(result.source.source())) {
                TachiyomiImageDecoder(result.source, options)
            } else {
                null
            }
        }

        private fun isApplicable(source: BufferedSource): Boolean {
            val type = source.peek().inputStream().buffered().use { stream ->
                ImageUtil.findImageType(stream)
            }
            // SY -->
            source.peek().inputStream().use { stream ->
                if (CbzCrypto.detectCoverImageArchive(stream)) return true
            }
            // SY <--
            return when (type) {
                ImageUtil.ImageType.AVIF, ImageUtil.ImageType.JXL, ImageUtil.ImageType.HEIF -> true
                else -> false
            }
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }

    companion object {
        var displayProfile: ByteArray? = null
    }
}
