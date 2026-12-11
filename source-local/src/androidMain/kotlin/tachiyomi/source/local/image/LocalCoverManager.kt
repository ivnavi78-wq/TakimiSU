package tachiyomi.source.local.image

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.storage.DiskUtil
import mihon.core.archive.ZipWriter
import tachiyomi.core.common.storage.nameWithoutExtension
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.source.local.io.LocalSourceFileSystem
import java.io.IOException
import java.io.InputStream

private const val DEFAULT_COVER_NAME = "cover.jpg"
private const val COVER_ARCHIVE_NAME = "cover.cbi"

// KMK -->
private const val STAGING_NAME = ".takimisu-local-cover.tmp"
private const val BACKUP_PREFIX = ".takimisu-previous-"
// KMK <--

actual class LocalCoverManager(
    private val context: Context,
    private val fileSystem: LocalSourceFileSystem,
) {

    // KMK -->
    @Synchronized
    actual fun find(mangaUrl: String): UniFile? {
        return fileSystem.getMangaDirectory(mangaUrl)?.let(::findInDirectory)
    }

    @Synchronized
    internal fun findInDirectory(directory: UniFile): UniFile? {
        val files = directory.listFiles() ?: return null
        return files.firstOrNull { it.isCover() } ?: files.firstOrNull { it.isCoverBackup() }
    }

    private fun UniFile.isCover(): Boolean {
        return nameWithoutExtension.equals("cover", ignoreCase = true) && isFile &&
            ImageUtil.isImage(name) { openInputStream() }
    }

    private fun UniFile.isCoverBackup(): Boolean {
        val original = name?.takeIf { it.startsWith(BACKUP_PREFIX) }?.removePrefix(BACKUP_PREFIX)
        return original?.substringBeforeLast('.').equals("cover", ignoreCase = true) && isFile
    }

    @Synchronized
    actual fun update(manga: SManga, inputStream: InputStream, encrypted: Boolean): UniFile? {
        return inputStream.use { input ->
            val directory = fileSystem.getMangaDirectory(manga.url) ?: return null
            val files = directory.listFiles() ?: throw IOException("Cannot list local covers")
            val covers = files.filter { it.isCover() }
            val backups = files.filter { it.isCoverBackup() }
            if (covers.size > 1 || backups.size > 1) throw IOException("Ambiguous local cover files")
            val backup = backups.singleOrNull()
            val previous = covers.singleOrNull() ?: backup?.also {
                it.renameExactly(directory, it.name!!.removePrefix(BACKUP_PREFIX))
            }
            if (previous != backup && backup != null && !backup.delete()) {
                throw IOException("Cannot clean up previous local cover")
            }
            val oldName = previous?.name
            val targetName = when {
                encrypted -> COVER_ARCHIVE_NAME
                oldName != null && !oldName.equals(COVER_ARCHIVE_NAME, ignoreCase = true) -> oldName
                else -> DEFAULT_COVER_NAME
            }
            DiskUtil.createNoMediaFile(directory, context)
            directory.findFile(STAGING_NAME)?.let {
                if (!it.isFile || !it.delete()) throw IOException("Cannot clear unfinished local cover")
            }
            val staging = directory.createFile(STAGING_NAME)
                ?: throw IOException("Cannot create local cover")
            if (!staging.isFile || staging.name != STAGING_NAME) throw IOException("Unexpected staging file")
            try {
                if (encrypted) {
                    ZipWriter(context, staging, encrypt = true).use { it.write(input, DEFAULT_COVER_NAME) }
                } else {
                    staging.openOutputStream().use {
                        if (input.copyTo(it) == 0L) throw IOException("Empty local cover")
                    }
                }
                if (previous != null && oldName != null) previous.renameExactly(directory, BACKUP_PREFIX + oldName)
                try {
                    staging.renameExactly(directory, targetName)
                } catch (error: Exception) {
                    if (previous != null && oldName != null) {
                        runCatching { previous.renameExactly(directory, oldName) }.exceptionOrNull()
                            ?.let(error::addSuppressed)
                    }
                    throw error
                }
                manga.thumbnail_url = staging.uri.toString()
                if (previous != null && !previous.delete()) throw IOException("Cannot remove previous local cover")
                staging
            } finally {
                if (staging.name == STAGING_NAME) staging.delete()
            }
        }
    }

    private fun UniFile.renameExactly(directory: UniFile, target: String) {
        if (directory.findFile(target) != null || !renameTo(target) || name != target) {
            throw IOException("Cannot rename local cover")
        }
    }
    // KMK <--
}
