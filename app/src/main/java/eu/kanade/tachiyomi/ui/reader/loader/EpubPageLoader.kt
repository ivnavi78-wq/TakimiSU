package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import mihon.core.archive.EpubReader
import java.io.IOException

/**
 * Loader used to load a chapter from a .epub file.
 */
internal class EpubPageLoader(private val reader: EpubReader) : PageLoader() {

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        // KMK -->
        val caller = currentCoroutineContext()
        return reader.getImagesFromPages { caller.ensureActive() }.mapIndexed { i, path ->
            ReaderPage(i).apply {
                stream = { reader.getInputStream(path) ?: throw IOException("Missing EPUB image: $path") }
                status = Page.State.Ready
            }
        }
    }

    // KMK <--

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        reader.close()
    }
}
