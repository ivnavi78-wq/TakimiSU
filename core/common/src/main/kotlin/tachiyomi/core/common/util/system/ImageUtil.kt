package tachiyomi.core.common.util.system

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import androidx.annotation.ColorInt
import androidx.core.graphics.alpha
import androidx.core.graphics.applyCanvas
import androidx.core.graphics.blue
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import androidx.core.graphics.get
import androidx.core.graphics.green
import androidx.core.graphics.red
import androidx.exifinterface.media.ExifInterface
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.system.GLUtil
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import okio.buffer
import okio.source
import tachiyomi.decoder.Format
import tachiyomi.decoder.ImageDecoder
import java.io.File
import java.io.InputStream
import java.security.SecureRandom
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

object ImageUtil {

    fun isImage(name: String?, openStream: (() -> InputStream)? = null): Boolean {
        if (name == null) return false
        // SY -->
        if (File(name).extension.equals("cbi", ignoreCase = true)) return true
        // SY <--

        val extension = name.substringAfterLast('.')
        return ImageType.entries.any { it.extension == extension } || openStream?.let { findImageType(it) } != null
    }

    fun findImageType(openStream: () -> InputStream): ImageType? {
        return openStream().use { findImageType(it) }
    }

    fun findImageType(stream: InputStream): ImageType? {
        return try {
            when (getImageType(stream)?.format) {
                Format.Avif -> ImageType.AVIF
                Format.Gif -> ImageType.GIF
                Format.Heif -> ImageType.HEIF
                Format.Jpeg -> ImageType.JPEG
                Format.Jxl -> ImageType.JXL
                Format.Png -> ImageType.PNG
                Format.Webp -> ImageType.WEBP
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getExtensionFromMimeType(mime: String?, openStream: () -> InputStream): String {
        val type = mime?.let { ImageType.entries.find { it.mime == mime } } ?: findImageType(openStream)
        return type?.extension ?: "jpg"
    }

    // KMK -->
    enum class PageKind { STATIC, ANIMATED, UNKNOWN }

    /** A failed or incomplete header read never authorizes destructive pixel transforms. */
    fun pageKind(source: BufferedSource): PageKind {
        return try {
            val type = source.peek().inputStream().use { getImageType(it) } ?: return PageKind.UNKNOWN
            when (type.format) {
                Format.Gif -> PageKind.ANIMATED
                Format.Webp, Format.Heif -> if (type.isAnimated) PageKind.ANIMATED else PageKind.STATIC
                Format.Jpeg, Format.Png, Format.Avif, Format.Jxl -> if (type.isAnimated) PageKind.UNKNOWN else PageKind.STATIC
                else -> PageKind.UNKNOWN
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            PageKind.UNKNOWN
        }
    }

    fun isAnimatedAndSupported(source: BufferedSource): Boolean = pageKind(source) == PageKind.ANIMATED
    // KMK <--

    private fun getImageType(stream: InputStream): tachiyomi.decoder.ImageType? {
        val bytes = ByteArray(32)

        val marked = stream.markSupported()
        if (marked) stream.mark(bytes.size)
        var length = 0
        try {
            while (length < bytes.size) {
                val read = stream.read(bytes, length, bytes.size - length)
                if (read <= 0) break
                length += read
            }
        } finally {
            if (marked) stream.reset()
        }
        if (length == 0) return null

        return ImageDecoder.findType(bytes)
    }

    enum class ImageType(val mime: String, val extension: String) {
        AVIF("image/avif", "avif"),
        GIF("image/gif", "gif"),
        HEIF("image/heif", "heif"),
        JPEG("image/jpeg", "jpg"),
        JXL("image/jxl", "jxl"),
        PNG("image/png", "png"),
        WEBP("image/webp", "webp"),
    }

    /**
     * Check whether the image is wide (which we consider a double-page spread).
     *
     * @return true if the width is greater than the height
     */
    fun isWideImage(imageSource: BufferedSource): Boolean {
        val options = extractImageOptions(imageSource)
        return options.outWidth > options.outHeight
    }

    /**
     * Extract the 'side' part from [BufferedSource] and return it as [BufferedSource].
     */
    private fun decodeForPageTransform(source: BufferedSource): Bitmap? {
        // KMK -->
        if (pageKind(source) != PageKind.STATIC) return null
        // KMK <--
        val bounds = extractImageOptions(source)
        val width = bounds.outWidth
        val height = bounds.outHeight
        val budget = (Runtime.getRuntime().maxMemory() / 24L).coerceAtMost(16_000_000L)
        if (width <= 0 || height <= 0 || width.toLong() * height > budget) return null
        return source.peek().inputStream().use { BitmapFactory.decodeStream(it) }
    }

    private fun transformStaticPage(
        source: BufferedSource,
        transform: (Bitmap) -> Bitmap,
    ): BufferedSource {
        var input: Bitmap? = null
        var output: Bitmap? = null
        return try {
            val decoded = decodeForPageTransform(source) ?: return source
            input = decoded
            val transformed = transform(decoded)
            output = transformed
            val encoded = Buffer()
            check(transformed.compress(Bitmap.CompressFormat.PNG, 100, encoded.outputStream()))
            source.close()
            encoded
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            source
        } catch (e: OutOfMemoryError) {
            source
        } finally {
            if (output !== input) output?.recycle()
            input?.recycle()
        }
    }

    fun splitInHalf(imageSource: BufferedSource, side: Side, sidePadding: Int): BufferedSource =
        transformStaticPage(imageSource) { bitmap ->
            val height = bitmap.height
            val width = bitmap.width
            require(width >= 2)
            val split = width / 2
            val part = when (side) {
                Side.RIGHT -> Rect(split, 0, width, height)
                Side.LEFT -> Rect(0, 0, split, height)
            }
            val targetWidth = part.width().toLong() + sidePadding.coerceAtLeast(0)
            require(
                targetWidth in 1L..Int.MAX_VALUE.toLong() &&
                    targetWidth * height <= (Runtime.getRuntime().maxMemory() / 24L).coerceAtMost(16_000_000L),
            )
            val result = createBitmap(targetWidth.toInt(), height)
            try {
                result.applyCanvas { drawBitmap(bitmap, part, Rect(0, 0, targetWidth.toInt(), height), null) }
                result
            } catch (e: Throwable) {
                result.recycle()
                throw e
            }
        }

    fun rotateImage(imageSource: BufferedSource, degrees: Float): BufferedSource =
        transformStaticPage(imageSource) { bitmap -> rotateBitMap(bitmap, degrees) }

    private fun rotateBitMap(bitmap: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /**
     * Split the image into left and right parts, then merge them into a
     * new vertically-aligned image.
     */
    fun splitAndMerge(imageSource: BufferedSource, upperSide: Side): BufferedSource =
        transformStaticPage(imageSource) { bitmap ->
            val width = bitmap.width
            val height = bitmap.height
            require(width >= 2 && height <= Int.MAX_VALUE / 2)
            val half = width / 2
            val targetWidth = width - half
            val result = createBitmap(targetWidth, height * 2)
            try {
                val left = Rect(0, 0, half, height)
                val right = Rect(half, 0, width, height)
                val first = if (upperSide == Side.LEFT) left else right
                val second = if (upperSide == Side.LEFT) right else left
                result.applyCanvas {
                    drawBitmap(bitmap, first, Rect(0, 0, first.width(), height), null)
                    drawBitmap(bitmap, second, Rect(0, height, second.width(), height * 2), null)
                }
                result
            } catch (e: Throwable) {
                result.recycle()
                throw e
            }
        }

    enum class Side {
        RIGHT,
        LEFT,
    }

    // SY -->
    /**
     * Split the image into left and right parts, then merge them into a
     * new image with added center padding scaled relative to the height of the display view
     * to compensate for scaling.
     */
    fun addHorizontalCenterMargin(
        imageSource: BufferedSource,
        viewHeight: Int,
        backgroundContext: Context,
    ): BufferedSource = transformStaticPage(imageSource) { bitmap ->
        val height = bitmap.height
        val width = bitmap.width
        val centerPadding = 96 / (max(1, viewHeight) / height).coerceAtLeast(1)
        val targetWidth = width.toLong() + centerPadding
        require(
            targetWidth in 1L..Int.MAX_VALUE.toLong() &&
                targetWidth * height <= (Runtime.getRuntime().maxMemory() / 24L).coerceAtMost(16_000_000L),
        )
        val bgColor = chooseBackground(backgroundContext, imageSource.peek())
        bgColor.setBounds(width / 2, 0, width / 2 + centerPadding, height)
        val result = createBitmap(targetWidth.toInt(), height)
        try {
            result.applyCanvas {
                drawBitmap(bitmap, Rect(0, 0, width / 2, height), Rect(0, 0, width / 2, height), null)
                drawBitmap(
                    bitmap,
                    Rect(width / 2, 0, width, height),
                    Rect(width / 2 + centerPadding, 0, targetWidth.toInt(), height),
                    null,
                )
                bgColor.draw(this)
            }
            result
        } catch (e: Throwable) {
            result.recycle()
            throw e
        }
    }
    // SY <--

    /**
     * Splits tall images to improve performance of reader
     */
    fun splitTallImage(
        tmpDir: UniFile,
        imageFile: UniFile,
        filenamePrefix: String,
    ): UniFile = imageFile.openInputStream().source().buffer().use { imageSource ->
        // KMK -->
        if (pageKind(imageSource) != PageKind.STATIC) return@use imageFile
        // KMK <--
        val options = extractImageOptions(imageSource)
        if (options.outWidth <= 0 || options.outHeight.toLong() <= 3L * options.outWidth) return@use imageFile
        options.inJustDecodeBounds = false

        val bitmapRegionDecoder = getBitmapRegionDecoder(imageSource.inputStream()) ?: return@use imageFile
        val createdFiles = mutableListOf<UniFile>()
        try {
            val splitDataList = options.splitData
            if (splitDataList.size <= 1) return@use imageFile
            val names = splitDataList.map { splitImageName(filenamePrefix, it.index) }
            if (names.any { tmpDir.findFile(it) != null }) return@use imageFile

            for ((index, splitData) in splitDataList.withIndex()) {
                val splitFile = checkNotNull(tmpDir.createFile(names[index]))
                createdFiles.add(splitFile)
                val region = Rect(0, splitData.topOffset, splitData.splitWidth, splitData.bottomOffset)
                val splitBitmap = checkNotNull(bitmapRegionDecoder.decodeRegion(region, options))
                try {
                    splitFile.openOutputStream().use { outputStream ->
                        check(splitBitmap.compress(Bitmap.CompressFormat.JPEG, 100, outputStream)) {
                            "Failed to encode image segment"
                        }
                    }
                } finally {
                    splitBitmap.recycle()
                }
            }
            imageSource.close()
            check(imageFile.delete()) { "Failed to remove original image after splitting" }
            createdFiles.first()
        } catch (e: Throwable) {
            createdFiles.forEach { runCatching { it.delete() } }
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (e !is Exception && e !is OutOfMemoryError) throw e
            logcat(LogPriority.ERROR, e)
            imageFile
        } finally {
            bitmapRegionDecoder.recycle()
        }
    }

    private fun splitImageName(filenamePrefix: String, index: Int) = "${filenamePrefix}__${"%03d".format(
        Locale.ENGLISH,
        index + 1,
    )}.jpg"

    private val BitmapFactory.Options.splitData
        get(): List<SplitData> {
            val imageHeight = outHeight
            val imageWidth = outWidth

            // -1 so it doesn't try to split when imageHeight = optimalImageHeight
            val partCount = (imageHeight - 1) / optimalImageHeight + 1
            val optimalSplitHeight = imageHeight / partCount

            logcat {
                "Generating SplitData for image (height: $imageHeight): " +
                    "$partCount parts @ ${optimalSplitHeight}px height per part"
            }

            return buildList {
                val range = 0..<partCount
                for (index in range) {
                    // Only continue if the list is empty or there is image remaining
                    if (isNotEmpty() && imageHeight <= last().bottomOffset) break

                    val topOffset = index * optimalSplitHeight
                    var splitHeight = min(optimalSplitHeight, imageHeight - topOffset)

                    if (index == range.last) {
                        val remainingHeight = imageHeight - (topOffset + splitHeight)
                        splitHeight += remainingHeight
                    }

                    add(SplitData(index, topOffset, splitHeight, imageWidth))
                }
            }
        }

    data class SplitData(
        val index: Int,
        val topOffset: Int,
        val splitHeight: Int,
        val splitWidth: Int,
    ) {
        val bottomOffset = topOffset + splitHeight
    }

    fun canUseHardwareBitmap(bitmap: Bitmap): Boolean {
        return canUseHardwareBitmap(bitmap.width, bitmap.height)
    }

    fun canUseHardwareBitmap(imageSource: BufferedSource): Boolean {
        return with(extractImageOptions(imageSource)) {
            canUseHardwareBitmap(outWidth, outHeight)
        }
    }

    var hardwareBitmapThreshold: Int = GLUtil.SAFE_TEXTURE_LIMIT

    private fun canUseHardwareBitmap(width: Int, height: Int): Boolean {
        if (HARDWARE_BITMAP_UNSUPPORTED) return false
        return maxOf(width, height) <= hardwareBitmapThreshold
    }

    // KMK -->
    /** The native decoder reads the input during creation. Only the returned bitmap outlives this call. */
    fun decodeSpreadPage(openStream: () -> InputStream): Bitmap? = decodeReaderBitmap(false, openStream)

    private fun decodeReaderBitmap(preview: Boolean, openStream: () -> InputStream): Bitmap? {
        val decoder = openStream().use { ImageDecoder.newInstance(it) } ?: return null
        return try {
            val width = decoder.width
            val height = decoder.height
            if (width <= 0 || height <= 0) return null
            var sample = 1
            if (preview) {
                // Background selection only probes a few edge and centre pixels.
                while (width.toLong() / sample * (height / sample) > 1_048_576L) sample *= 2
            } else if (width.toLong() * height > spreadPixelLimit()) {
                return null
            }
            decoder.decode(sampleSize = sample)
        } finally {
            decoder.recycle()
        }
    }

    private fun spreadPixelLimit() = (Runtime.getRuntime().maxMemory() / 16L).coerceAtMost(32_000_000L)

    fun chooseBackground(context: Context, imageSource: BufferedSource): Drawable {
        val image = try {
            decodeReaderBitmap(true) { imageSource.inputStream() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            null
        } ?: return Color.WHITE.toDrawable()
        return try {
            chooseBackground(context, image)
        } finally {
            image.recycle()
        }
    }

    private fun chooseBackground(context: Context, image: Bitmap): Drawable {
        val whiteColor = Color.WHITE
        // KMK <--
        if (image.width < 50 || image.height < 50) {
            return whiteColor.toDrawable()
        }

        val top = 5
        val bot = image.height - 5
        val left = (image.width * 0.0275).toInt()
        val right = image.width - left
        val midX = image.width / 2
        val midY = image.height / 2
        val offsetX = (image.width * 0.01).toInt()
        val leftOffsetX = left - offsetX
        val rightOffsetX = right + offsetX

        val topLeftPixel = image[left, top]
        val topRightPixel = image[right, top]
        val midLeftPixel = image[left, midY]
        val midRightPixel = image[right, midY]
        val topCenterPixel = image[midX, top]
        val botLeftPixel = image[left, bot]
        val bottomCenterPixel = image[midX, bot]
        val botRightPixel = image[right, bot]

        val topLeftIsDark = topLeftPixel.isDark()
        val topRightIsDark = topRightPixel.isDark()
        val midLeftIsDark = midLeftPixel.isDark()
        val midRightIsDark = midRightPixel.isDark()
        val topMidIsDark = topCenterPixel.isDark()
        val botLeftIsDark = botLeftPixel.isDark()
        val botRightIsDark = botRightPixel.isDark()

        var darkBG =
            (topLeftIsDark && (botLeftIsDark || botRightIsDark || topRightIsDark || midLeftIsDark || topMidIsDark)) ||
                (topRightIsDark && (botRightIsDark || botLeftIsDark || midRightIsDark || topMidIsDark))

        val topAndBotPixels =
            listOf(topLeftPixel, topCenterPixel, topRightPixel, botRightPixel, bottomCenterPixel, botLeftPixel)
        val isNotWhiteAndCloseTo = topAndBotPixels.mapIndexed { index, color ->
            val other = topAndBotPixels[(index + 1) % topAndBotPixels.size]
            !color.isWhite() && color.isCloseTo(other)
        }
        if (isNotWhiteAndCloseTo.all { it }) {
            return topLeftPixel.toDrawable()
        }

        val cornerPixels = listOf(topLeftPixel, topRightPixel, botLeftPixel, botRightPixel)
        val numberOfWhiteCorners = cornerPixels.map { cornerPixel -> cornerPixel.isWhite() }
            .filter { it }
            .size
        if (numberOfWhiteCorners > 2) {
            darkBG = false
        }

        var blackColor = when {
            topLeftIsDark -> topLeftPixel
            topRightIsDark -> topRightPixel
            botLeftIsDark -> botLeftPixel
            botRightIsDark -> botRightPixel
            else -> whiteColor
        }

        var overallWhitePixels = 0
        var overallBlackPixels = 0
        var topBlackStreak = 0
        var topWhiteStreak = 0
        var botBlackStreak = 0
        var botWhiteStreak = 0
        outer@ for (x in intArrayOf(left, right, leftOffsetX, rightOffsetX)) {
            var whitePixelsStreak = 0
            var whitePixels = 0
            var blackPixelsStreak = 0
            var blackPixels = 0
            var blackStreak = false
            var whiteStreak = false
            val notOffset = x == left || x == right
            inner@ for ((index, y) in (0..<image.height step image.height / 25).withIndex()) {
                val pixel = image[x, y]
                val pixelOff = image[x + (if (x < image.width / 2) -offsetX else offsetX), y]
                if (pixel.isWhite()) {
                    whitePixelsStreak++
                    whitePixels++
                    if (notOffset) {
                        overallWhitePixels++
                    }
                    if (whitePixelsStreak > 14) {
                        whiteStreak = true
                    }
                    if (whitePixelsStreak > 6 && whitePixelsStreak >= index - 1) {
                        topWhiteStreak = whitePixelsStreak
                    }
                } else {
                    whitePixelsStreak = 0
                    if (pixel.isDark() && pixelOff.isDark()) {
                        blackPixels++
                        if (notOffset) {
                            overallBlackPixels++
                        }
                        blackPixelsStreak++
                        if (blackPixelsStreak >= 14) {
                            blackStreak = true
                        }
                        continue@inner
                    }
                }
                if (blackPixelsStreak > 6 && blackPixelsStreak >= index - 1) {
                    topBlackStreak = blackPixelsStreak
                }
                blackPixelsStreak = 0
            }
            if (blackPixelsStreak > 6) {
                botBlackStreak = blackPixelsStreak
            } else if (whitePixelsStreak > 6) {
                botWhiteStreak = whitePixelsStreak
            }
            when {
                blackPixels > 22 -> {
                    if (x == right || x == rightOffsetX) {
                        blackColor = when {
                            topRightIsDark -> topRightPixel
                            botRightIsDark -> botRightPixel
                            else -> blackColor
                        }
                    }
                    darkBG = true
                    overallWhitePixels = 0
                    break@outer
                }
                blackStreak -> {
                    darkBG = true
                    if (x == right || x == rightOffsetX) {
                        blackColor = when {
                            topRightIsDark -> topRightPixel
                            botRightIsDark -> botRightPixel
                            else -> blackColor
                        }
                    }
                    if (blackPixels > 18) {
                        overallWhitePixels = 0
                        break@outer
                    }
                }
                whiteStreak || whitePixels > 22 -> darkBG = false
            }
        }

        val topIsBlackStreak = topBlackStreak > topWhiteStreak
        val bottomIsBlackStreak = botBlackStreak > botWhiteStreak
        if (overallWhitePixels > 9 && overallWhitePixels > overallBlackPixels) {
            darkBG = false
        }
        if (topIsBlackStreak && bottomIsBlackStreak) {
            darkBG = true
        }

        val isLandscape = context.resources.configuration?.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (isLandscape) {
            return when {
                darkBG -> blackColor.toDrawable()
                else -> whiteColor.toDrawable()
            }
        }

        val botCornersIsWhite = botLeftPixel.isWhite() && botRightPixel.isWhite()
        val topCornersIsWhite = topLeftPixel.isWhite() && topRightPixel.isWhite()

        val topCornersIsDark = topLeftIsDark && topRightIsDark
        val botCornersIsDark = botLeftIsDark && botRightIsDark

        val topOffsetCornersIsDark = image[leftOffsetX, top].isDark() && image[rightOffsetX, top].isDark()
        val botOffsetCornersIsDark = image[leftOffsetX, bot].isDark() && image[rightOffsetX, bot].isDark()

        val gradient = when {
            darkBG && botCornersIsWhite -> {
                intArrayOf(blackColor, blackColor, whiteColor, whiteColor)
            }
            darkBG && topCornersIsWhite -> {
                intArrayOf(whiteColor, whiteColor, blackColor, blackColor)
            }
            darkBG -> {
                return blackColor.toDrawable()
            }
            topIsBlackStreak ||
                (
                    topCornersIsDark &&
                        topOffsetCornersIsDark &&
                        (topMidIsDark || overallBlackPixels > 9)
                    ) -> {
                intArrayOf(blackColor, blackColor, whiteColor, whiteColor)
            }
            bottomIsBlackStreak ||
                (
                    botCornersIsDark &&
                        botOffsetCornersIsDark &&
                        (bottomCenterPixel.isDark() || overallBlackPixels > 9)
                    ) -> {
                intArrayOf(whiteColor, whiteColor, blackColor, blackColor)
            }
            else -> {
                return whiteColor.toDrawable()
            }
        }

        return GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            gradient,
        )
    }

    private fun @receiver:ColorInt Int.isDark(): Boolean =
        red < 40 && blue < 40 && green < 40 && alpha > 200

    private fun @receiver:ColorInt Int.isCloseTo(other: Int): Boolean =
        abs(red - other.red) < 30 && abs(green - other.green) < 30 && abs(blue - other.blue) < 30

    private fun @receiver:ColorInt Int.isWhite(): Boolean =
        red + blue + green > 740

    /**
     * Used to check an image's dimensions without loading it in the memory.
     */
    private fun extractImageOptions(imageSource: BufferedSource): BitmapFactory.Options {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        imageSource.peek().inputStream().use { BitmapFactory.decodeStream(it, null, options) }
        return options
    }

    /**
     * Creates random exif metadata used as padding to make
     * the size of files inside  CBZ archives unique
     */
    fun addPaddingToImageExif(imageFile: File) {
        try {
            val charPool: List<Char> = ('a'..'z') + ('A'..'Z') + ('0'..'9')
            val padding = List(SecureRandom().nextInt(16384) + 16384) { charPool.random() }.joinToString("")
            val exif = ExifInterface(imageFile.absolutePath)
            exif.setAttribute("UserComment", padding)
            exif.saveAttributes()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
        }
    }
    // SY <--

    private fun getBitmapRegionDecoder(imageStream: InputStream): BitmapRegionDecoder? {
        return BitmapRegionDecoder.newInstance(imageStream)
    }

    private val optimalImageHeight = getDisplayMaxHeightInPx * 2

    // The former Coil device blacklist applied only to Android 8.0/8.1.
    // Retain the public property for existing consumers; API 36+ uses the texture-size limit.
    val HARDWARE_BITMAP_UNSUPPORTED: Boolean = false

    // SY -->
    fun mergeBitmaps(
        imageBitmap: Bitmap,
        imageBitmap2: Bitmap,
        isLTR: Boolean,
        centerMargin: Int,
        @ColorInt background: Int = Color.WHITE,
        progressCallback: ((Int) -> Unit)? = null,
    ): BufferedSource {
        val height = imageBitmap.height
        val width = imageBitmap.width
        val height2 = imageBitmap2.height
        val width2 = imageBitmap2.width

        val maxHeight = max(height, height2)

        val resultWidth = width.toLong() + width2 + centerMargin
        require(
            resultWidth in 1L..Int.MAX_VALUE.toLong() &&
                resultWidth * maxHeight <= spreadPixelLimit(),
        ) {
            "Combined image exceeds memory budget"
        }
        val result = createBitmap(resultWidth.toInt(), maxHeight)
        try {
            val canvas = Canvas(result)
            canvas.drawColor(background)
            val upperPart = Rect(
                if (isLTR) 0 else width2 + centerMargin,
                (maxHeight - height) / 2,
                (if (isLTR) 0 else width2 + centerMargin) + width,
                height + (maxHeight - height) / 2,
            )

            canvas.drawBitmap(imageBitmap, imageBitmap.rect, upperPart, null)
            progressCallback?.invoke(98)
            val bottomPart = Rect(
                if (!isLTR) 0 else width + centerMargin,
                (maxHeight - height2) / 2,
                (if (!isLTR) 0 else width + centerMargin) + width2,
                height2 + (maxHeight - height2) / 2,
            )

            canvas.drawBitmap(imageBitmap2, imageBitmap2.rect, bottomPart, null)
            progressCallback?.invoke(99)

            val output = Buffer()
            check(result.compress(Bitmap.CompressFormat.JPEG, 100, output.outputStream())) { "Cannot encode combined image" }
            progressCallback?.invoke(100)
            return output
        } finally {
            result.recycle()
        }
    }

    private val Bitmap.rect: Rect
        get() = Rect(0, 0, width, height)
    // SY <--
}

val getDisplayMaxHeightInPx: Int
    get() = Resources.getSystem().displayMetrics.let { max(it.heightPixels, it.widthPixels) }
