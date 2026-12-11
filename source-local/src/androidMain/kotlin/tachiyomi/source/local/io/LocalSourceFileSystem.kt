package tachiyomi.source.local.io

import com.hippo.unifile.UniFile
import tachiyomi.domain.storage.service.StorageManager
import java.io.IOException

actual class LocalSourceFileSystem(
    private val storageManager: StorageManager,
) {

    actual fun getBaseDirectory(): UniFile? {
        return storageManager.getLocalSourceDirectory()
    }

    actual fun getFilesInBaseDirectory(): List<UniFile> {
        return getBaseDirectory()?.listFiles().orEmpty().toList()
    }

    actual fun getMangaDirectory(name: String): UniFile? {
        return getBaseDirectory()
            ?.findFile(name)
            ?.takeIf { it.isDirectory }
    }

    actual fun getFilesInMangaDirectory(name: String): List<UniFile> {
        // KMK -->
        val directory = getMangaDirectory(name) ?: throw IOException("Local title directory unavailable")
        val files = directory.listFiles() ?: throw IOException("Cannot list local title directory")
        if (files.isEmpty() && !directory.canRead()) throw IOException("Local title directory unreadable")
        return files.toList()
        // KMK <--
    }
}
