package eu.kanade.tachiyomi.data.download

import android.content.Context
import androidx.core.content.edit
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * This class is used to persist active downloads across application restarts.
 */
class DownloadStore(
    context: Context,
    private val sourceManager: SourceManager = Injekt.get(),
    private val json: Json = Injekt.get(),
    private val getManga: GetManga = Injekt.get(),
    private val getChapter: GetChapter = Injekt.get(),
) {

    /**
     * Preference file where active downloads are stored.
     */
    private val preferences = context.getSharedPreferences("active_downloads", Context.MODE_PRIVATE)

    /**
     * Counter used to keep the queue order.
     */
    private var counter: Long? = null

    /**
     * Adds a list of downloads to the store.
     *
     * @param downloads the list of downloads to add.
     */
    @Synchronized
    fun addAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { putString(getKey(it), serialize(it)) }
        }
    }

    /**
     * Removes a download from the store.
     *
     * @param download the download to remove.
     */
    @Synchronized
    fun remove(download: Download) {
        preferences.edit {
            remove(getKey(download))
        }
    }

    /**
     * Removes a list of downloads from the store.
     *
     * @param downloads the download to remove.
     */
    @Synchronized
    fun removeAll(downloads: List<Download>) {
        preferences.edit {
            downloads.forEach { remove(getKey(it)) }
        }
    }

    /**
     * Removes all the downloads from the store.
     */
    @Synchronized
    fun clear() {
        preferences.edit {
            clear()
        }
    }

    /**
     * Returns the preference's key for the given download.
     *
     * @param download the download.
     */
    private fun getKey(download: Download): String {
        return download.chapter.id.toString()
    }

    /**
     * Read the persisted queue without deleting it. A process may die before
     * the resolved entries reach the in-memory queue.
     */
    internal suspend fun restore(): List<RestoredDownload> {
        val entries = preferences.all.mapNotNull { (key, value) ->
            val raw = value as? String ?: return@mapNotNull null
            val entry = deserialize(raw) ?: return@mapNotNull null
            if (key != entry.chapterId.toString()) return@mapNotNull null
            Triple(key, raw, entry)
        }.sortedWith(compareBy({ it.third.order }, { it.third.chapterId }))

        val cachedManga = mutableMapOf<Long, Manga?>()
        val downloads = mutableListOf<RestoredDownload>()
        for ((key, raw, entry) in entries) {
            currentCoroutineContext().ensureActive()
            if (entry.mangaId !in cachedManga) {
                cachedManga[entry.mangaId] = getManga.await(entry.mangaId)
            }
            val manga = cachedManga[entry.mangaId] ?: continue
            val source = sourceManager.get(manga.source) as? HttpSource ?: continue
            val chapter = getChapter.await(entry.chapterId) ?: continue
            if (chapter.mangaId != manga.id) continue
            downloads.add(RestoredDownload(key, raw, Download(source, manga, chapter)))
        }
        return downloads
    }

    // KMK -->
    private val readerHolds = mutableMapOf<String, RestoredDownload>()

    @Synchronized
    internal fun holdForReader(download: Download): RestoredDownload? {
        val key = getKey(download)
        val raw = preferences.getString(key, null) ?: return null
        val record = deserialize(raw) ?: return null
        if (record.chapterId != download.chapter.id || record.mangaId != download.manga.id) return null
        return RestoredDownload(key, raw, download).also { readerHolds[key] = it }
    }

    @Synchronized
    internal fun currentEntries(entries: List<RestoredDownload>): List<Download> {
        val current = preferences.all
        return entries.filter { current[it.key] == it.raw && readerHolds[it.key]?.raw != it.raw }.map { it.download }
    }

    @Synchronized
    internal fun releaseReaderHolds(entries: List<RestoredDownload>): List<Download> {
        val current = preferences.all
        return entries.mapNotNull { entry ->
            if (readerHolds[entry.key] !== entry) return@mapNotNull null
            readerHolds.remove(entry.key)
            entry.download.takeIf { current[entry.key] == entry.raw }
        }
    }

    @Synchronized
    internal fun discardReaderHold(entry: RestoredDownload) {
        if (readerHolds[entry.key] !== entry) return
        readerHolds.remove(entry.key)
        if (preferences.getString(entry.key, null) == entry.raw) preferences.edit { remove(entry.key) }
    }
    // KMK <--

    @Synchronized
    fun removeChapters(chapters: List<Chapter>) {
        val owners = chapters.associate { it.id.toString() to it.mangaId }
        val current = preferences.all
        preferences.edit {
            owners.forEach { (key, mangaId) ->
                val entry = (current[key] as? String)?.let(::deserialize)
                if (entry != null && entry.chapterId.toString() == key && entry.mangaId == mangaId) {
                    remove(key)
                }
            }
        }
    }

    @Synchronized
    fun removeManga(mangaId: Long) {
        val current = preferences.all
        preferences.edit {
            current.forEach { (key, raw) ->
                val entry = (raw as? String)?.let(::deserialize)
                if (entry != null && entry.chapterId.toString() == key && entry.mangaId == mangaId) {
                    remove(key)
                }
            }
        }
    }

    /** Include saved entries that are not yet represented in the visible queue. */
    @Synchronized
    fun hasDownloads(mangaId: Long?): Boolean {
        val entries = preferences.all
        if (mangaId == null) return entries.isNotEmpty()
        return entries.any { (key, raw) ->
            val entry = (raw as? String)?.let(::deserialize)
            entry != null && entry.chapterId.toString() == key && entry.mangaId == mangaId
        }
    }

    /** Replace the visible queue in one editor operation, retaining unresolved entries. */
    @Synchronized
    fun replaceVisible(previous: List<Download>, next: List<Download>) {
        val nextKeys = next.map(::getKey).toSet()
        preferences.edit {
            previous.forEach { if (getKey(it) !in nextKeys) remove(getKey(it)) }
            next.forEach { putString(getKey(it), serialize(it)) }
        }
    }

    /**
     * Preserve the persisted ordering across restarts. The old JSON integer
     * order is also a valid Long, so existing entries remain readable.
     */
    private fun serialize(download: Download): String {
        val order = counter ?: preferences.all.values.asSequence()
            .mapNotNull { (it as? String)?.let(::deserialize)?.order }
            .maxOrNull()
            ?.coerceIn(-1L, Long.MAX_VALUE - 1L)
            ?.plus(1L)
            ?: 0L
        counter = if (order == Long.MAX_VALUE) order else order + 1L
        val obj = DownloadObject(download.manga.id, download.chapter.id, order)
        return json.encodeToString(obj)
    }

    /**
     * Restore a download from a string.
     *
     * @param string the download as string.
     */
    private fun deserialize(string: String): DownloadObject? {
        return try {
            json.decodeFromString<DownloadObject>(string)
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Class used for download serialization
 *
 * @param mangaId the id of the manga.
 * @param chapterId the id of the chapter.
 * @param order the order of the download in the queue.
 */
@Serializable
private data class DownloadObject(val mangaId: Long, val chapterId: Long, val order: Long)

internal data class RestoredDownload(val key: String, val raw: String, val download: Download)
