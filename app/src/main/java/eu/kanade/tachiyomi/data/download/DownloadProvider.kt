package eu.kanade.tachiyomi.data.download

import android.content.Context
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.util.lang.Hash.md5
import eu.kanade.tachiyomi.util.storage.DiskUtil
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.storage.displayablePath
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.i18n.MR
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

/**
 * This class is used to provide the directories where the downloads should be saved.
 * It uses the following path scheme: /<root downloads dir>/<source name>/<manga>/<chapter>
 *
 * @param context the application context.
 */
class DownloadProvider(
    private val context: Context,
    private val storageManager: StorageManager = Injekt.get(),
    private val libraryPreferences: LibraryPreferences = Injekt.get(),
    // SY -->
    private val downloadPreferences: DownloadPreferences = Injekt.get(),
    // SY <--
) {

    internal val renameJournal by lazy { DownloadRenameJournal(context) }

    private val downloadsDir: UniFile?
        get() = storageManager.getDownloadsDirectory()

    /**
     * Returns the download directory for a manga. For internal use only.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    internal fun getMangaDir(mangaTitle: String, source: Source): Result<UniFile> {
        val downloadsDir = downloadsDir
        if (downloadsDir == null) {
            logcat(LogPriority.ERROR) { "Failed to create download directory" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_download_directory)),
            )
        }

        val sourceDirName = getSourceDirName(source)
        val sourceDir = downloadsDir.createDirectory(sourceDirName)
        if (sourceDir == null) {
            val displayablePath = downloadsDir.displayablePath + "/$sourceDirName"
            logcat(LogPriority.ERROR) { "Failed to create source download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        val mangaDirName = getMangaDirName(mangaTitle)
        val mangaDir = sourceDir.createDirectory(mangaDirName)
        if (mangaDir == null) {
            val displayablePath = sourceDir.displayablePath + "/$mangaDirName"
            logcat(LogPriority.ERROR) { "Failed to create manga download directory: $displayablePath" }
            return Result.failure(
                IOException(context.stringResource(MR.strings.storage_failed_to_create_directory, displayablePath)),
            )
        }

        return Result.success(mangaDir)
    }

    /**
     * Returns the download directory for a source if it exists.
     *
     * @param source the source to query.
     */
    fun findSourceDir(source: Source): UniFile? {
        // KMK -->
        return if (source.isLocal()) {
            storageManager.getLocalSourceDirectory()
        } else {
            // KMK <--
            downloadsDir?.findFile(getSourceDirName(source))
        }
    }

    /**
     * Returns the download directory for a manga if it exists.
     *
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the manga.
     */
    fun findMangaDir(mangaTitle: String, source: Source): UniFile? {
        val sourceDir = findSourceDir(source)
        return sourceDir?.findFile(getMangaDirName(mangaTitle))
    }

    internal data class RenameInventory(val directory: UniFile?, val files: List<UniFile>)

    /** Null means inventory failed; an empty inventory means absence was observed. */
    internal fun inventoryForRename(manga: Manga, source: Source): RenameInventory? {
        val root = downloadsDir ?: return null
        if (!root.isDirectory) return null
        val sourceName = getSourceDirName(source)
        val sourceFiles = root.listFiles() ?: return null
        if (sourceFiles.any { it.name == null }) return null
        val sourceMatches = sourceFiles.filter {
            it.name?.let(MigrationDownloadCleanupPolicy::nameKey) == MigrationDownloadCleanupPolicy.nameKey(sourceName)
        }
        if (sourceMatches.isEmpty()) return RenameInventory(null, emptyList())
        val sourceDir = sourceMatches.singleOrNull()?.takeIf { it.isDirectory && it.name == sourceName } ?: return null
        val mangaName = getMangaDirName(manga.ogTitle)
        val mangaFiles = sourceDir.listFiles() ?: return null
        if (mangaFiles.any { it.name == null }) return null
        val mangaMatches = mangaFiles.filter {
            it.name?.let(MigrationDownloadCleanupPolicy::nameKey) == MigrationDownloadCleanupPolicy.nameKey(mangaName)
        }
        if (mangaMatches.isEmpty()) return RenameInventory(null, emptyList())
        val directory = mangaMatches.singleOrNull()?.takeIf { it.isDirectory && it.name == mangaName } ?: return null
        val files = directory.listFiles()?.toList() ?: return null
        if (files.any { it.name == null }) return null
        return RenameInventory(directory, files)
    }

    internal fun findObservedRenameArtifact(
        inventory: RenameInventory,
        entry: DownloadRenameJournal.Entry,
    ): UniFile? {
        val directory = inventory.directory ?: return null
        val aliases = inventory.files.filter {
            it.name?.let(MigrationDownloadCleanupPolicy::nameKey) == MigrationDownloadCleanupPolicy.nameKey(entry.artifactName)
        }
        val file = aliases.singleOrNull() ?: return null
        return file.takeIf {
            entry.matchesArtifact(directory.uri.toString(), it.name, it.uri.toString(), it.isDirectory, it.isFile)
        }
    }

    /**
     * Returns the download directory for a chapter if it exists.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query
     * @param mangaTitle the title of the manga to query.
     * @param source the source of the chapter.
     */
    fun findChapterDir(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        mangaTitle: String,
        source: Source,
    ): UniFile? {
        val mangaDir = findMangaDir(mangaTitle, source) ?: return null
        if (source.isLocal()) {
            return getValidChapterDirNames(chapterName, chapterScanlator, chapterUrl).asSequence()
                .mapNotNull { mangaDir.findFile(it) }
                .firstOrNull()
        }
        return findDownloadedChapter(mangaDir, chapterName, chapterScanlator, chapterUrl)
    }

    /**
     * Returns a list of downloaded directories for the chapters that exist.
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    fun findChapterDirs(chapters: List<Chapter>, manga: Manga, source: Source): Pair<UniFile?, List<UniFile>> {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source) ?: return null to emptyList()
        return mangaDir to chapters.mapNotNull { chapter ->
            // KMK -->
            if (source.isLocal()) {
                val splitUrl = chapter.url.split('/', limit = 2)
                if (splitUrl.size < 2) {
                    null
                } else {
                    val (mangaDirName, chapterDirName) = splitUrl
                    mangaDir.findFile(chapterDirName)
                        ?: storageManager.getLocalSourceDirectory()?.findFile(mangaDirName)?.findFile(chapterDirName)
                }
            } else {
                // KMK <--
                findDownloadedChapter(mangaDir, chapter.name, chapter.scanlator, chapter.url)
            }
        }
    }

    private fun findDownloadedChapter(
        mangaDir: UniFile,
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
    ): UniFile? {
        return getValidChapterDirNames(chapterName, chapterScanlator, chapterUrl).asSequence()
            .mapNotNull { mangaDir.findFile(it) }
            .firstOrNull { it.isDirectory || (it.isFile && it.name?.endsWith(".cbz", ignoreCase = true) == true) }
    }

    // SY -->
    /** Protect only chapters that can claim a pending rename's old or target path. */
    internal fun protectedRenameChapterIds(chapters: List<Chapter>, pending: List<DownloadRenameJournal.Entry>?): Set<Long> {
        if (pending == null) return chapters.map { it.id }.toSet()
        if (pending.isEmpty()) return emptySet()
        val protectedIds = pending.map { it.chapterId }.toSet()
        val protectedNames = pending.flatMap {
            getValidChapterDirNames(it.nextName, it.nextScanlator, it.chapterUrl) + it.artifactName
        }.toSet()
        val protectedKeys = protectedNames.map(MigrationDownloadCleanupPolicy::nameKey).toSet()
        return chapters.filter { chapter ->
            chapter.id in protectedIds ||
                getValidChapterDirNames(chapter.name, chapter.scanlator, chapter.url).any { name ->
                    MigrationDownloadCleanupPolicy.nameKey(name) in protectedKeys ||
                        protectedNames.any { it.equals(name, ignoreCase = true) }
                }
        }.map { it.id }.toSet()
    }

    /**
     * Returns a list of all files in manga directory
     *
     * @param chapters the chapters to query.
     * @param manga the manga of the chapter.
     * @param source the source of the chapter.
     */
    fun findUnmatchedChapterDirs(
        chapters: List<Chapter>,
        manga: Manga,
        source: Source,
    ): List<UniFile> {
        val mangaDir = findMangaDir(/* SY --> */ manga.ogTitle /* SY <-- */, source) ?: return emptyList()
        val pending = if (source.isLocal()) emptyList() else renameJournal.forManga(manga.id) ?: return emptyList()
        // Pending intents may refer to a file whose current chapter name no longer resolves.
        val knownNames = (
            chapters.flatMap { ch ->
                getValidChapterDirNames(ch.name, ch.scanlator, ch.url)
            } + pending.map { it.artifactName }
            ).map(MigrationDownloadCleanupPolicy::nameKey).toSet()
        // A temporary directory may belong to a running or resumable download.
        // Do not offer it as orphaned content here.
        return mangaDir.listFiles().orEmpty().filter { file ->
            val name = file.name ?: return@filter false
            !name.endsWith(Downloader.TMP_DIR_SUFFIX, ignoreCase = true) &&
                !name.startsWith(".") && MigrationDownloadCleanupPolicy.nameKey(name) !in knownNames
        }
    }
    // SY <--

    /**
     * Returns the download directory name for a source.
     *
     * @param source the source to query.
     */
    fun getSourceDirName(source: Source): String {
        return DiskUtil.buildValidFilename(
            source.toString(),
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames().get(),
        )
    }

    /**
     * Returns the download directory name for a manga.
     *
     * @param mangaTitle the title of the manga to query.
     */
    fun getMangaDirName(mangaTitle: String): String {
        return DiskUtil.buildValidFilename(
            mangaTitle,
            disallowNonAscii = libraryPreferences.disallowNonAsciiFilenames().get(),
        )
    }

    /**
     * Returns the chapter directory name for a chapter.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query.
     * @param chapterUrl url of the chapter to query.
     */
    fun getChapterDirName(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
        disallowNonAsciiFilenames: Boolean = libraryPreferences.disallowNonAsciiFilenames().get(),
        // SY -->
        includeChapterUrlHash: Boolean = downloadPreferences.includeChapterUrlHash().get(),
        // SY <--
    ): String {
        var dirName = sanitizeChapterName(chapterName)
        if (!chapterScanlator.isNullOrBlank()) {
            dirName = chapterScanlator + "_" + dirName
        }
        // Subtract 7 bytes for hash and underscore, 4 bytes for .cbz
        dirName = DiskUtil.buildValidFilename(dirName, DiskUtil.MAX_FILE_NAME_BYTES - 11, disallowNonAsciiFilenames)
        /* SY --> */ if (includeChapterUrlHash) /* SY <-- */ dirName += "_" + md5(chapterUrl).take(6)
        return dirName
    }

    /**
     * Returns list of names that might have been previously used as
     * the directory name for a chapter.
     * Add to this list if naming pattern ever changes.
     *
     * @param chapterName the name of the chapter to query.
     * @param chapterScanlator scanlator of the chapter to query.
     * @param chapterUrl url of the chapter to query.
     */
    private fun getLegacyChapterDirNames(
        chapterName: String,
        chapterScanlator: String?,
        chapterUrl: String,
    ): List<String> {
        val sanitizedChapterName = sanitizeChapterName(chapterName)
        val chapterNameV1 = DiskUtil.buildValidFilename(
            when {
                !chapterScanlator.isNullOrBlank() -> "${chapterScanlator}_$sanitizedChapterName"
                else -> sanitizedChapterName
            },
        )

        // The two preferences are independent. Checking only the opposite pair
        // misses downloads created when just one preference was changed.
        val ascii = libraryPreferences.disallowNonAsciiFilenames().get()
        val hash = downloadPreferences.includeChapterUrlHash().get()
        return buildList {
            add(chapterNameV1)
            add(getChapterDirName(chapterName, chapterScanlator, chapterUrl, !ascii, hash))
            add(getChapterDirName(chapterName, chapterScanlator, chapterUrl, ascii, !hash))
            add(getChapterDirName(chapterName, chapterScanlator, chapterUrl, !ascii, !hash))
        }.distinct()
    }

    /**
     * Return the new name for the chapter (in case it's empty or blank)
     *
     * @param chapterName the name of the chapter
     */
    private fun sanitizeChapterName(chapterName: String): String {
        return chapterName.ifBlank {
            "Chapter"
        }
    }

    fun isChapterDirNameChanged(oldChapter: Chapter, newChapter: Chapter): Boolean {
        return getChapterDirName(oldChapter.name, oldChapter.scanlator, oldChapter.url) !=
            getChapterDirName(newChapter.name, newChapter.scanlator, newChapter.url)
    }

    /**
     * Returns valid downloaded chapter directory names.
     *
     * @param chapterName the name of the chapter.
     * @param chapterScanlator the scanlator group for the chapter, if any.
     * @param chapterUrl the unique URL of the chapter.
     */
    fun getValidChapterDirNames(chapterName: String, chapterScanlator: String?, chapterUrl: String): List<String> {
        val chapterDirName = getChapterDirName(chapterName, chapterScanlator, chapterUrl)
        val legacyChapterDirNames = getLegacyChapterDirNames(chapterName, chapterScanlator, chapterUrl)

        return buildList {
            // Folder of images
            add(chapterDirName)
            // Archived chapters
            add("$chapterDirName.cbz")

            // any legacy names
            legacyChapterDirNames.forEach {
                add(it)
                add("$it.cbz")
            }
        }.distinct()
    }
}
