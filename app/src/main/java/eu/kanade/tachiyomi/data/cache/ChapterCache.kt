package eu.kanade.tachiyomi.data.cache

import android.content.Context
import android.text.format.Formatter
import com.jakewharton.disklrucache.DiskLruCache
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import logcat.LogPriority
import okhttp3.Response
import okio.buffer
import okio.sink
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import java.io.File
import java.io.IOException

/**
 * Class used to create chapter cache
 * For each image in a chapter a file is created
 * For each chapter a Json list is created and converted to a file.
 * The files are in format *md5key*.0
 *
 * @param context the application context.
 */
class ChapterCache(
    private val context: Context,
    private val json: Json,
    // SY -->
    // KMK -->
    private val readerPreferences: ReaderPreferences,
    // KMK <--
    // SY <--
) {

    // --> EH
    // KMK -->
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // KMK <--

    /** Cache class used for cache management.  */
    private val diskCache = setupDiskCache(readerPreferences.cacheSize().get().toLong())
    private val pageListSessions = PageListCacheSessions<String>()

    // KMK -->
    // DiskLruCache skips active editors during remove. Serialize only publication with clear, never network I/O.
    private var imageGeneration = 0L
    // KMK <--

    init {
        readerPreferences.cacheSize().changes()
            .onEach {
                // Resize the existing journal instead of opening a second cache over it.
                val maxSize = it.toLong().coerceAtLeast(1L) * 1024 * 1024
                if (diskCache.maxSize != maxSize) diskCache.maxSize = maxSize
            }
            .launchIn(scope)
    }
    // <-- EH

    /**
     * Returns directory of cache.
     */
    private val cacheDir: File = diskCache.directory

    /**
     * Returns real size of directory.
     */
    private val realSize: Long
        get() = DiskUtil.getDirectorySize(cacheDir)

    /**
     * Returns real size of directory in human readable format.
     */
    val readableSize: String
        get() = Formatter.formatFileSize(context, realSize)

    // --> EH
    // Cache size is in MB
    private fun setupDiskCache(cacheSize: Long): DiskLruCache {
        return DiskLruCache.open(
            File(context.cacheDir, "chapter_disk_cache"),
            PARAMETER_APP_VERSION,
            PARAMETER_VALUE_COUNT,
            cacheSize.coerceAtLeast(1L) * 1024 * 1024,
        )
    }
    // <-- EH

    /**
     * Get page list from cache.
     *
     * @param chapter the chapter.
     * @return the list of pages.
     */
    fun getPageListFromCache(chapter: Chapter): List<Page> {
        // Get the key for the chapter.
        val key = DiskUtil.hashKeyForDisk(getKey(chapter))

        val snapshot = diskCache.get(key) ?: throw IOException("Page list cache miss")
        return snapshot.use {
            json.decodeFromString<List<Page>>(it.getString(0)).also { pages ->
                if (pages.isEmpty()) throw IOException("Empty cached page list")
            }
        }
    }

    internal fun beginPageListSession(chapter: Chapter): PageListCacheSessions.Session<String> =
        pageListSessions.begin(getKey(chapter))

    // KMK -->
    /** Warm the selected replacement on IO before the bridge is installed. Clear or a newer loader wins. */
    internal suspend fun verifyReplacement(
        chapter: Chapter,
        resolveByIndex: suspend (Page) -> String,
        fetch: suspend () -> List<Page>,
    ): Boolean {
        // The HTTP loader renumbers the pages and drops transient URIs. Only accept what it can use.
        val start = if (!chapter.read || readerPreferences.preserveReadingPosition().get()) chapter.lastPageRead else 0L
        fun startIndex(pages: List<Page>) = start.coerceIn(0L, pages.lastIndex.toLong()).toInt()
        fun usable(page: Page) = if (page.imageUrl.isNullOrEmpty()) page.url.isNotBlank() else !page.imageUrl.isNullOrBlank()
        try {
            val cached = getPageListFromCache(chapter)
            if (usable(cached[startIndex(cached)])) return true
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: Exception) {
            // A cache miss needs a real page list from this donor.
        }
        val session = beginPageListSession(chapter)
        try {
            val pages = fetch()
            if (pages.isEmpty()) return false
            val index = startIndex(pages)
            val page = pages[index]
            val ready = if (usable(page)) {
                pages
            } else {
                // An extension may resolve even a completely blank Page by index.
                // Resolve just the starting page, saving the result for the reader.
                val first = Page(index, page.url)
                if (page.url.isBlank()) first.imageUrl = resolveByIndex(first).takeIf { it.isNotBlank() } ?: return false
                pages.toMutableList().also { it[index] = first }
            }
            kotlinx.coroutines.currentCoroutineContext().ensureActive()
            return pageListSessions.finish(session) { putPageListToCache(chapter, ready) }
        } finally {
            pageListSessions.finish(session)
        }
    }
    // KMK <--

    internal fun finishPageListSession(
        session: PageListCacheSessions.Session<String>,
        chapter: Chapter,
        pages: List<Page>?,
    ) {
        // KMK -->
        // The cache outlives the reader. Retire the session even if no pages were loaded.
        scope.launch {
            pageListSessions.finish(session) {
                if (!pages.isNullOrEmpty()) putPageListToCache(chapter, pages)
            }
        }
        // KMK <--
    }

    /**
     * Add page list to disk cache.
     *
     * @param chapter the chapter.
     * @param pages list of pages.
     */
    private fun putPageListToCache(chapter: Chapter, pages: List<Page>) {
        // An empty page list is never a valid cache entry.
        if (pages.isEmpty()) return

        // Initialize the editor (edits the values for an entry).
        var editor: DiskLruCache.Editor? = null

        try {
            val cachedValue = json.encodeToString(pages)
            // Get editor from md5 key.
            val key = DiskUtil.hashKeyForDisk(getKey(chapter))
            editor = diskCache.edit(key) ?: return

            // Write chapter urls to cache.
            editor.newOutputStream(0).sink().buffer().use {
                it.writeUtf8(cachedValue)
            }

            editor.commit()
        } catch (e: Exception) {
            logcat(LogPriority.WARN) { "Failed to put page list to cache" }
            // Ignore.
        } finally {
            editor?.abortUnlessCommitted()
        }
    }

    /**
     * Returns true if image is in cache.
     *
     * @param imageUrl url of image.
     * @return true if in cache otherwise false.
     */
    fun isImageInCache(imageUrl: String): Boolean {
        return try {
            diskCache.get(DiskUtil.hashKeyForDisk(imageUrl)).use { it != null }
        } catch (_: IOException) {
            false
        }
    }

    /**
     * Get image file from url.
     *
     * @param imageUrl url of image.
     * @return path of image.
     */
    fun getImageFile(imageUrl: String): File {
        // Get file from md5 key.
        val imageName = DiskUtil.hashKeyForDisk(imageUrl) + ".0"
        return File(diskCache.directory, imageName)
    }

    // KMK -->
    internal fun beginImageRequest(): Long = synchronized(diskCache) { imageGeneration }
    // KMK <--

    /**
     * Add image to cache.
     *
     * @param imageUrl url of image.
     * @param response http response from page.
     * @return false if a clear invalidated this request or another editor owns the entry.
     * @throws IOException image error.
     */
    @Throws(IOException::class)
    fun putImageToCache(
        imageUrl: String,
        response: Response,
        // KMK -->
        generation: Long = beginImageRequest(),
        // KMK <--
        checkActive: () -> Unit = {},
    ): Boolean {
        // Initialize editor (edits the values for an entry).
        var editor: DiskLruCache.Editor? = null

        // KMK -->
        val key = DiskUtil.hashKeyForDisk(imageUrl)
        // KMK <--
        try {
            checkActive()
            if (!response.isSuccessful) throw IOException("Image HTTP status: ${response.code}")
            // KMK -->
            val activeEditor = synchronized(diskCache) {
                if (generation != imageGeneration) return false
                diskCache.edit(key)
            } ?: return false
            editor = activeEditor
            // KMK <--

            val expected = response.body.contentLength()
            var written = 0L
            response.body.byteStream().use { input ->
                activeEditor.newOutputStream(0).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        checkActive()
                        val count = input.read(buffer)
                        if (count == -1) break
                        if (count == 0) throw IOException("Image read stalled")
                        output.write(buffer, 0, count)
                        written += count
                    }
                }
            }
            if (written == 0L || (expected >= 0L && expected != written)) {
                throw IOException("Incomplete image response")
            }
            checkActive()
            // KMK -->
            synchronized(diskCache) {
                if (generation != imageGeneration) return false
                // DiskLruCache masks output errors. Abort a short replacement while the old entry is still intact.
                if (File(cacheDir, "$key.0.tmp").length() != written) throw IOException("Incomplete cache write")
                activeEditor.commit()
                editor = null
                // The editor may swallow an I/O failure. Do not publish an absent or truncated image.
                if (getImageFile(imageUrl).length() != written) {
                    diskCache.remove(key)
                    throw IOException("Incomplete cache entry")
                }
            }
            return true
        } finally {
            try {
                response.body.close()
            } finally {
                editor?.let { unfinished ->
                    synchronized(diskCache) {
                        unfinished.abortUnlessCommitted()
                        if (generation != imageGeneration) diskCache.remove(key)
                    }
                }
            }
            // KMK <--
        }
    }

    fun clear(): Int {
        // KMK --> A reader opened before Clear must not put its signed page URLs back on exit.
        pageListSessions.invalidateAll()
        return synchronized(diskCache) {
            imageGeneration++
            // Only committed files are cache entries. Leave the journal and live editor files to DiskLruCache.
            cacheDir.list()?.count { name ->
                if (!name.endsWith(".0")) return@count false
                try {
                    diskCache.remove(name.removeSuffix(".0"))
                } catch (_: IOException) {
                    logcat(LogPriority.WARN) { "Failed to remove file from cache" }
                    false
                } catch (_: IllegalArgumentException) {
                    false
                }
            } ?: 0
        }
        // KMK <--
    }

    private fun getKey(chapter: Chapter): String {
        // KMK --> Concatenation let (1, "23") and (12, "3") share one cache entry.
        return "pages:${chapter.mangaId}:${chapter.url}"
        // KMK <--
    }
}

/** Application cache version.  */
private const val PARAMETER_APP_VERSION = 1

/** The number of values per cache entry. Must be positive.  */
private const val PARAMETER_VALUE_COUNT = 1
