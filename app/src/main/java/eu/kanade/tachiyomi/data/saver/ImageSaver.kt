package eu.kanade.tachiyomi.data.saver

import android.content.ContentUris
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.content.contentValuesOf
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import eu.kanade.tachiyomi.util.storage.getUriCompat
import kotlinx.coroutines.CancellationException
import logcat.LogPriority
import okio.IOException
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

class ImageSaver(
    val context: Context,
) {

    // KMK -->
    fun save(image: Image): Uri = when (image) {
        is Image.Cover -> save(image, ImageUtil.ImageType.JPEG) { output ->
            if (!image.bitmap.compress(Bitmap.CompressFormat.JPEG, 100, output)) {
                throw IOException(context.stringResource(MR.strings.error_saving_picture))
            }
        }
        is Image.Page -> image.inputStream().buffered().use { input ->
            val type = ImageUtil.findImageType(input) ?: throw IllegalArgumentException("Not an image")
            save(image, type) { output -> input.copyTo(output) }
        }
    }

    private fun save(image: Image, type: ImageUtil.ImageType, write: (OutputStream) -> Unit): Uri {
        val filename = DiskUtil.buildValidFilename("${image.name}.${type.extension}")
        return when (val location = image.location) {
            Location.Cache -> {
                val destFile = File(context.cacheImageDir, filename)
                destFile.parentFile?.mkdirs()
                destFile.outputStream().use(write)
                destFile.getUriCompat(context)
            }
            is Location.Pictures -> saveToMediaStore(location, type, filename, write)
        }
    }

    @Synchronized
    private fun saveToMediaStore(
        location: Location.Pictures,
        type: ImageUtil.ImageType,
        filename: String,
        write: (OutputStream) -> Unit,
    ): Uri {
        val isMimeTypeSupported = MimeTypeMap.getSingleton().hasMimeType(type.mime)
        val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
        val collection = if (isMimeTypeSupported) {
            MediaStore.Images.Media.getContentUri(volume)
        } else {
            MediaStore.Files.getContentUri(volume)
        }

        val relativePath = listOf(
            if (isMimeTypeSupported) Environment.DIRECTORY_PICTURES else Environment.DIRECTORY_DOCUMENTS,
            context.stringResource(MR.strings.app_name),
            location.relativePath,
        ).filter(String::isNotEmpty).joinToString(File.separator, postfix = File.separator)
        val resolver = context.contentResolver
        val savedUri = findExistingImage(collection, relativePath, filename)
        if (savedUri != null) {
            replaceOwnedImage(savedUri, write)
            return savedUri
        }
        val error = context.stringResource(MR.strings.error_saving_picture)
        val picture = resolver.insert(
            collection,
            contentValuesOf(
                MediaStore.MediaColumns.RELATIVE_PATH to relativePath,
                MediaStore.MediaColumns.DISPLAY_NAME to filename,
                MediaStore.MediaColumns.MIME_TYPE to type.mime,
                MediaStore.MediaColumns.DATE_MODIFIED to Instant.now().epochSecond,
                MediaStore.MediaColumns.IS_PENDING to 1,
            ),
        ) ?: throw IOException(error)

        try {
            val output = resolver.openOutputStream(picture, "wt") ?: throw IOException(error)
            output.use(write)
            if (resolver.update(picture, contentValuesOf(MediaStore.MediaColumns.IS_PENDING to 0), null, null) != 1) {
                throw IOException(error)
            }
        } catch (e: Throwable) {
            try {
                resolver.delete(picture, null, null)
            } catch (cleanup: Exception) {
                e.addSuppressed(cleanup)
            }
            if (e is CancellationException || e !is Exception) throw e
            logcat(LogPriority.ERROR, e) { "Failed to save image" }
            throw IOException(error, e)
        }

        return picture
    }

    private fun replaceOwnedImage(uri: Uri, write: (OutputStream) -> Unit) {
        val resolver = context.contentResolver
        val staged = File.createTempFile("picture-new-", null, context.cacheDir)
        try {
            staged.outputStream().use(write)
            val previous = File.createTempFile("picture-old-", null, context.cacheDir)
            try {
                val input = resolver.openInputStream(uri) ?: throw IOException("Gallery image unavailable")
                input.use { source -> previous.outputStream().use { source.copyTo(it) } }
                fun replace(file: File) {
                    val output = resolver.openOutputStream(uri, "wt") ?: throw IOException("Gallery image unavailable")
                    output.use { target -> file.inputStream().use { it.copyTo(target) } }
                }
                try {
                    replace(staged)
                } catch (failure: Exception) {
                    try {
                        replace(previous)
                    } catch (rollback: Exception) {
                        failure.addSuppressed(rollback)
                    }
                    throw failure
                }
            } finally {
                previous.delete()
            }
        } finally {
            staged.delete()
        }
    }

    private fun findExistingImage(collection: Uri, path: String, filename: String): Uri? {
        val columns = arrayOf(MediaStore.MediaColumns._ID)
        val selection = "${MediaStore.MediaColumns.RELATIVE_PATH}=? AND " +
            "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME}=?"
        return context.contentResolver.query(
            collection,
            columns,
            selection,
            arrayOf(path, filename, context.packageName),
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) ContentUris.withAppendedId(collection, cursor.getLong(0)) else null
        }
    }
    // KMK <--
}

sealed class Image(
    open val name: String,
    open val location: Location,
) {
    data class Cover(
        val bitmap: Bitmap,
        override val name: String,
        override val location: Location,
    ) : Image(name, location)

    data class Page(
        val inputStream: () -> InputStream,
        override val name: String,
        override val location: Location,
    ) : Image(name, location)
}

sealed interface Location {
    @ConsistentCopyVisibility
    data class Pictures private constructor(val relativePath: String) : Location {
        companion object {
            fun create(relativePath: String = ""): Pictures {
                return Pictures(relativePath)
            }
        }
    }

    data object Cache : Location
}
