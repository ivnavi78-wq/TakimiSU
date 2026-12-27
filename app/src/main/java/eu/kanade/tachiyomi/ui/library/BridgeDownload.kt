package eu.kanade.tachiyomi.ui.library

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.system.ImageUtil
import java.io.InputStream

// KMK -->
/** Follow the download loader's page order without unpacking a CBZ or decoding the images. */
internal suspend fun bridgeDownloadReadable(download: UniFile, context: Context): Boolean {
    val caller = currentCoroutineContext()
    fun readable(name: String?, stream: InputStream): Boolean = stream.use {
        if (name?.endsWith(".cbi", ignoreCase = true) == true) it.read() >= 0 else ImageUtil.findImageType(it) != null
    }

    if (!download.isFile) {
        val first = download.listFiles().orEmpty().sortedBy { it.name }.firstOrNull {
            caller.ensureActive()
            it.isFile && ImageUtil.isImage(it.name) { it.openInputStream() }
        } ?: return false
        return readable(first.name, first.openInputStream())
    }
    return download.archiveReader(context).use { reader ->
        if (reader.wrongPassword == true) return false
        val first = reader.useEntries { entries ->
            entries.filter { entry ->
                caller.ensureActive()
                entry.isFile && ImageUtil.isImage(entry.name) { checkNotNull(reader.getInputStream(entry)) }
            }.minWithOrNull { a, b -> a.name.compareToCaseInsensitiveNaturalOrder(b.name) }
        } ?: return false
        readable(first.name, reader.getInputStream(first) ?: return false)
    }
}
// KMK <--
