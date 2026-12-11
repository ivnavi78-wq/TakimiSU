package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil
import uy.kohesive.injekt.injectLazy
import java.io.File
import java.io.IOException

/**
 * Loader used to load a chapter from an archive file.
 */
internal class ArchivePageLoader(private val reader: ArchiveReader) : PageLoader() {
    // SY -->
    private val context: Application by injectLazy()
    private val readerPreferences: ReaderPreferences by injectLazy()
    private val archiveMode = readerPreferences.archiveReaderMode().get()
    private val tmpDir = File(context.externalCacheDir ?: context.cacheDir, "reader_${java.util.UUID.randomUUID()}")

    init {
        try {
            reader.wrongPassword?.let { wrongPassword ->
                if (wrongPassword) {
                    error("Incorrect archive password")
                }
            }
        } catch (error: Throwable) {
            try {
                reader.close()
            } catch (cleanup: Exception) {
                error.addSuppressed(cleanup)
            } finally {
                tmpDir.deleteRecursively()
            }
            throw error
        }
    }
    // SY <--

    override var isLocal: Boolean = true

    // KMK -->
    private var diskPages: List<ReaderPage>? = null

    private suspend fun extractToDisk(): List<ReaderPage> {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (!tmpDir.mkdirs() && !tmpDir.isDirectory) throw IOException("Cannot create reader cache")
        val files = mutableListOf<Pair<String, File>>()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        reader.forEachEntry { entry, input ->
            caller.ensureActive()
            if (entry.isFile && ImageUtil.isImage(entry.name) { reader.getInputStream(entry.name)!! }) {
                val file = File(tmpDir, files.size.toString())
                file.outputStream().use { output ->
                    while (true) {
                        caller.ensureActive()
                        val count = input.read(buffer)
                        if (count < 0) break
                        if (count == 0) throw IOException("Archive read stalled")
                        output.write(buffer, 0, count)
                    }
                }
                files.add(entry.name to file)
            }
        }
        val pages = files.sortedWith { a, b -> a.first.compareToCaseInsensitiveNaturalOrder(b.first) }
            .mapIndexed { index, (_, file) ->
                ReaderPage(index).apply {
                    stream = { file.inputStream() }
                    status = Page.State.Ready
                }
            }
        reader.close()
        return pages
    }

    override suspend fun getPages(): List<ReaderPage> {
        if (archiveMode == ReaderPreferences.ArchiveReaderMode.CACHE_TO_DISK) {
            return diskPages ?: extractToDisk().also { diskPages = it }
        }
        // KMK <--
        val caller = currentCoroutineContext()
        caller.ensureActive()
        return reader.useEntries { entries ->
            entries
                .filter {
                    caller.ensureActive()
                    it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! }
                }
                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                .mapIndexed { i, entry ->
                    caller.ensureActive()
                    // SY -->
                    val imageBytes by lazy {
                        if (archiveMode == ReaderPreferences.ArchiveReaderMode.LOAD_INTO_MEMORY) {
                            reader.getInputStream(entry.name)!!.buffered().use { it.readBytes() }
                        } else {
                            null
                        }
                    }
                    // SY <--
                    ReaderPage(i).apply {
                        // SY -->
                        stream = { imageBytes?.inputStream() ?: reader.getInputStream(entry.name)!! }
                        // SY <--
                        status = Page.State.Ready
                    }
                }
                .toList()
        }
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        if (isRecycled) return
        super.recycle()
        try {
            reader.close()
        } finally {
            tmpDir.deleteRecursively()
        }
        // SY <--
    }
}
