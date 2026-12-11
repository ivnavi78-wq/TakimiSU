package eu.kanade.tachiyomi.ui.reader.loader

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.util.system.ImageUtil
import java.io.IOException

/**
 * Loader used to load a chapter from a directory given on [file].
 */
internal class DirectoryPageLoader(val file: UniFile) : PageLoader() {

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val files = file.listFiles() ?: throw IOException("Cannot list chapter pages")
        if (files.isEmpty() && !file.canRead()) throw IOException("Chapter directory unreadable")
        return files
            .filter {
                caller.ensureActive()
                !it.isDirectory && ImageUtil.isImage(it.name) { it.openInputStream() }
            }
            .sortedWith { f1, f2 -> f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty()) }
            .mapIndexed { i, file ->
                caller.ensureActive()
                val streamFn = { file.openInputStream() }
                ReaderPage(i).apply {
                    stream = streamFn
                    status = Page.State.Ready
                }
            }
    }
}
