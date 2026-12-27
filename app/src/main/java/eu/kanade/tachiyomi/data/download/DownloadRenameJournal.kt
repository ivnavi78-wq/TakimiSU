package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.util.AtomicFile
import eu.kanade.tachiyomi.util.storage.VerifiedPayloadWriter
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import java.io.File
import java.io.FileNotFoundException

/**
 * Local, verified write-ahead evidence for chapter filename changes. No file is
 * moved by this store. An unreadable journal is not an empty journal.
 */
internal class DownloadRenameJournal(context: Context) {

    @Serializable
    data class Entry(
        val mangaId: Long,
        val sourceId: Long,
        val mangaUrl: String,
        val mangaTitle: String,
        val chapterId: Long,
        val chapterUrl: String,
        val previousName: String,
        val previousScanlator: String?,
        val nextName: String,
        val nextScanlator: String?,
        val directoryUri: String,
        val artifactUri: String,
        val artifactName: String,
        val artifactIsDirectory: Boolean,
        // KMK --> A persisted URI can point to a different archive after a user replacement.
        val archiveLength: Long? = null,
        val archiveModified: Long? = null,
        val archiveSha256: String? = null,
        // KMK <--
    ) {
        // KMK --> A legacy intent without archive evidence cannot authorize a file move.
        fun matchesArchive(length: Long, modified: Long): Boolean =
            !artifactIsDirectory && length > 0L && modified > 0L &&
                length == archiveLength && modified == archiveModified
        // KMK <--

        fun matchesOwner(manga: Manga): Boolean =
            manga.id == mangaId && manga.source == sourceId && manga.url == mangaUrl && manga.ogTitle == mangaTitle

        fun matchesPrevious(chapter: Chapter): Boolean =
            matchesChapter(chapter) && chapter.name == previousName && chapter.scanlator.orEmpty() == previousScanlator.orEmpty()

        fun matchesNext(chapter: Chapter): Boolean =
            matchesChapter(chapter) && chapter.name == nextName && chapter.scanlator.orEmpty() == nextScanlator.orEmpty()

        /** A filename alone, including a normalized alias, is not ownership evidence. */
        fun matchesArtifact(directory: String, name: String?, uri: String, isDirectory: Boolean, isFile: Boolean): Boolean =
            directory == directoryUri && name == artifactName && uri == artifactUri &&
                isDirectory == artifactIsDirectory &&
                if (isDirectory) !isFile else isFile && artifactName.endsWith(".cbz", ignoreCase = true)

        private fun matchesChapter(chapter: Chapter): Boolean =
            chapter.id == chapterId && chapter.mangaId == mangaId && chapter.url == chapterUrl
    }

    private val path = File(context.applicationContext.filesDir, "takimisu_download_rename_journal.json")
    private val atomic = AtomicFile(path)
    private val json = Json { ignoreUnknownKeys = true }
    private var loaded = false
    private var entries = emptyList<Entry>()

    @Synchronized
    fun forManga(mangaId: Long): List<Entry>? {
        if (!load()) return null
        return entries.filter { it.mangaId == mangaId }
    }

    @Synchronized
    fun record(additions: List<Entry>): Boolean {
        if (!load()) return false
        val next = (entries + additions).distinct()
        if (!validEntries(next)) return false
        return next == entries || persist(next)
    }

    @Synchronized
    fun finish(entry: Entry): Boolean {
        if (!load() || entry !in entries) return false
        return persist(entries - entry)
    }

    private fun load(): Boolean {
        if (loaded) return true
        return try {
            val candidate = json.decodeFromString<List<Entry>>(atomic.readFully().toString(Charsets.UTF_8))
            if (!validEntries(candidate)) return false
            entries = candidate
            loaded = true
            true
        } catch (_: FileNotFoundException) {
            val names = runCatching { path.parentFile?.list() }.getOrNull() ?: return false
            loaded = names.none { it == path.name || it == path.name + ".bak" || it == path.name + ".new" }
            if (loaded) entries = emptyList()
            loaded
        } catch (_: Exception) {
            logcat(LogPriority.WARN) { "Cannot read download rename journal" }
            false
        }
    }

    private fun persist(next: List<Entry>): Boolean {
        return try {
            val verified = VerifiedPayloadWriter.write(
                json.encodeToString(next).toByteArray(Charsets.UTF_8),
                atomic::startWrite,
                atomic::finishWrite,
                atomic::failWrite,
                atomic::readFully,
            )
            if (verified) entries = next else loaded = false
            verified
        } catch (_: Exception) {
            loaded = false
            logcat(LogPriority.WARN) { "Cannot persist download rename journal" }
            false
        }
    }

    companion object {
        internal fun validEntries(entries: List<Entry>): Boolean =
            entries.size <= 4096 &&
                entries.map { it.chapterId }.distinct().size == entries.size &&
                entries.map { it.artifactUri }.distinct().size == entries.size &&
                entries.map { it.directoryUri to MigrationDownloadCleanupPolicy.nameKey(it.artifactName) }.distinct().size == entries.size &&
                entries.all {
                    it.mangaId > 0L && it.chapterId > 0L &&
                        it.mangaUrl.isNotBlank() && it.chapterUrl.isNotBlank() &&
                        it.directoryUri.isNotBlank() && it.artifactUri.isNotBlank() &&
                        it.artifactName.isNotBlank() && '/' !in it.artifactName && '\\' !in it.artifactName &&
                        it.artifactName != "." && it.artifactName != ".." &&
                        (it.previousName != it.nextName || it.previousScanlator.orEmpty() != it.nextScanlator.orEmpty())
                }
    }
}
