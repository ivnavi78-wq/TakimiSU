package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import mihon.core.archive.archiveReader
import uy.kohesive.injekt.injectLazy
import java.io.IOException

/**
 * Loader used to load a chapter from the downloaded chapters.
 */
internal class DownloadPageLoader(
    // KMK -->
    private val resolvedFile: UniFile,
    private val downloadManager: DownloadManager,
    // KMK <--
) : PageLoader() {

    private val context: Application by injectLazy()

    private var archivePageLoader: ArchivePageLoader? = null

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        // KMK -->
        return if (resolvedFile.isFile) {
            getPagesFromArchive(resolvedFile)
        } else {
            getPagesFromDirectory(resolvedFile)
        }
        // KMK <--
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        archivePageLoader?.recycle()
    }

    private suspend fun getPagesFromArchive(file: UniFile): List<ReaderPage> {
        val loader = archivePageLoader ?: ArchivePageLoader(file.archiveReader(context)).also { archivePageLoader = it }
        return loader.getPages()
    }

    private fun getPagesFromDirectory(file: UniFile): List<ReaderPage> {
        val pages = downloadManager.buildPageList(file)
        return pages.map { page ->
            ReaderPage(page.index, page.url, page.imageUrl) {
                val uri = page.uri ?: throw IOException("Missing downloaded page URI")
                context.contentResolver.openInputStream(uri) ?: throw IOException("Cannot open downloaded page")
            }.apply {
                status = Page.State.Ready
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        archivePageLoader?.loadPage(page)
    }
}
