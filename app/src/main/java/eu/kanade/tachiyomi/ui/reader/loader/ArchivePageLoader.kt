package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil
import uy.kohesive.injekt.injectLazy
import java.io.File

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
            if (archiveMode == ReaderPreferences.ArchiveReaderMode.CACHE_TO_DISK) {
                tmpDir.mkdirs()
                reader.useEntries { entries ->
                    entries
                        .filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                        .forEachIndexed { index, entry ->
                            val file = File(tmpDir, "%08d_%s".format(java.util.Locale.ROOT, index, entry.name.substringAfterLast("/")))
                            val input = reader.getInputStream(entry.name) ?: throw java.io.IOException("Archive entry unavailable")
                            input.use {
                                file.outputStream().use { output -> it.copyTo(output) }
                            }
                        }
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

    override suspend fun getPages(): List<ReaderPage> {
        // Disk mode has already extracted its pages; no archive stream is needed.
        if (archiveMode == ReaderPreferences.ArchiveReaderMode.CACHE_TO_DISK) {
            reader.close()
            return DirectoryPageLoader(UniFile.fromFile(tmpDir)!!).getPages()
        }
        return reader.useEntries { entries ->
            entries
                .filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                .mapIndexed { i, entry ->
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
