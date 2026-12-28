package eu.kanade.tachiyomi.data.backup.create

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupCategorySnapshotPolicy
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.PreparedBackupArchive
import eu.kanade.tachiyomi.data.backup.create.creators.CategoriesBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.ExtensionStoresBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.FeedBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.MangaBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SavedSearchBackupCreator
import eu.kanade.tachiyomi.data.backup.create.creators.SourcesBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSource
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.openBackupInput
import eu.kanade.tachiyomi.data.backup.openBackupOutput
import eu.kanade.tachiyomi.data.backup.restore.portablePayload
import eu.kanade.tachiyomi.data.backup.restore.restorers.ReadingSessionRestorePolicy
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.protobuf.ProtoBuf
import logcat.LogPriority
import okio.buffer
import okio.sink
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetMergedManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.time.Instant
import java.util.Date
import java.util.Locale
import java.util.UUID

class BackupCreator(
    private val context: Context,
    private val isAutoBackup: Boolean,

    private val parser: ProtoBuf = Injekt.get(),
    private val getFavorites: GetFavorites = Injekt.get(),
    private val backupPreferences: BackupPreferences = Injekt.get(),
    private val mangaRepository: MangaRepository = Injekt.get(),

    private val categoriesBackupCreator: CategoriesBackupCreator = CategoriesBackupCreator(),
    private val mangaBackupCreator: MangaBackupCreator = MangaBackupCreator(),
    private val preferenceBackupCreator: PreferenceBackupCreator = PreferenceBackupCreator(),
    private val extensionStoresBackupCreator: ExtensionStoresBackupCreator = ExtensionStoresBackupCreator(),
    private val sourcesBackupCreator: SourcesBackupCreator = SourcesBackupCreator(),
    // KMK -->
    private val feedBackupCreator: FeedBackupCreator = FeedBackupCreator(),
    // KMK <--
    // SY -->
    private val savedSearchBackupCreator: SavedSearchBackupCreator = SavedSearchBackupCreator(),
    private val getMergedManga: GetMergedManga = Injekt.get(),
    // SY <--
) {

    internal var unconfirmedFrozenCount = 0
        private set

    suspend fun backup(uri: Uri, options: BackupOptions): String {
        unconfirmedFrozenCount = 0
        try {
            // Resolve the destination before gathering data, but never rotate existing backups yet.
            val autoDirectory = if (isAutoBackup) {
                UniFile.fromUri(context, uri) ?: error("Backup directory unavailable")
            } else {
                null
            }
            // KMK -->
            val (fileUri, verifiedIdentity) = createVerifiedBackup(uri, autoDirectory, options)
            val caller = currentCoroutineContext()

            if (autoDirectory != null) {
                // Rotate only verified archives of the same kind. Partial files never evict a complete one.
                val partial = unconfirmedFrozenCount > 0
                if (!partial) backupPreferences.lastAutoBackupTimestamp().set(Instant.now().toEpochMilli())
                val filenamePattern = if (partial) PARTIAL_FILENAME_REGEX else FILENAME_REGEX
                // KMK <--
                currentCoroutineContext().ensureActive()
                // KMK --> Unknown SAF providers have no conditional delete or stable file identity.
                if (verifiedIdentity == null) return fileUri.toString()
                val rotation = BackupRotationTarget(context.contentResolver)
                try {
                    val current = documentKey(fileUri)
                    fun inventory(): Map<BackupRetentionPolicy.Document, UniFile> {
                        val files = autoDirectory.listFiles { _, filename -> filenamePattern.matches(filename) }.orEmpty()
                        val inventory = mutableMapOf<BackupRetentionPolicy.Document, UniFile>()
                        for (file in files) {
                            caller.ensureActive()
                            if (!file.isFile) continue
                            val name = checkNotNull(file.name)
                            check(filenamePattern.matches(name))
                            val id = documentKey(file.uri)
                            val identity = rotation.identity(file.uri) ?: return emptyMap()
                            if (id == current && identity != verifiedIdentity) return emptyMap()
                            val document = BackupRetentionPolicy.Document(id, name, file.lastModified(), identity.bytes, identity)
                            if (inventory.put(document, file) != null) return emptyMap()
                        }
                        return inventory
                    }
                    val decoder = BackupDecoder(context, parser)
                    BackupRetentionPolicy.rotate(
                        current = current,
                        keepExisting = if (partial) 1 else MAX_AUTO_BACKUPS - 1,
                        inventory = ::inventory,
                        checkCancelled = { caller.ensureActive() },
                        isValid = { previous ->
                            try {
                                val decoded = decoder.decode(previous.uri) { caller.ensureActive() }
                                val portable = portablePayload(decoded.backupPreferences)
                                val missing = portable?.let { TakimiBackupManager.decodePortableSnapshot(it).unconfirmedFrozenCount } ?: 0
                                if (partial) missing > 0 else missing == 0
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                // Unknown/corrupt candidates never consume a verified retention slot.
                                false
                            }
                        },
                        remove = { document, previous ->
                            rotation.remove(previous.uri, checkNotNull(document.identity), caller::ensureActive)
                        },
                    )
                    // KMK <--
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    logcat(LogPriority.WARN) { "Backup rotation failed; validated backup retained" }
                }
            }

            return fileUri.toString()
        } catch (e: Exception) {
            if (e !is CancellationException) logcat(LogPriority.ERROR) { "Backup creation failed" }
            throw e
        }
    }

    // KMK -->
    private fun documentKey(uri: Uri) = if (DocumentsContract.isDocumentUri(context, uri)) {
        "${uri.authority}/${DocumentsContract.getDocumentId(uri)}"
    } else {
        uri.toString()
    }

    // Keep the prepared payload and decoded readback out of the rotation call frame.
    private suspend fun createVerifiedBackup(
        uri: Uri,
        autoDirectory: UniFile?,
        options: BackupOptions,
    ): Pair<Uri, BackupRetentionPolicy.Identity?> {
        var file: UniFile? = null
        val archive = PreparedBackupArchive()
        val rotation = BackupRotationTarget(context.contentResolver)
        var localDestination: BackupRetentionPolicy.Identity? = null
        val caller = currentCoroutineContext()
        // KMK <--
        try {
            if (autoDirectory == null) {
                file = UniFile.fromUri(context, uri)
                if (file == null || !file.isFile) {
                    throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
                }
                val input = context.contentResolver.openBackupInput(file.uri, caller::ensureActive)
                input.use {
                    if (it.read() != -1) throw IOException("Backup destination is not empty; choose a new file")
                }
            }

            val prepared = eu.kanade.tachiyomi.data.library.TakimiTimings.measure(
                eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.BACKUP_PAYLOAD,
            ) { archive.encode(caller::ensureActive) { emit -> preparePayload(options, emit) } }
            if (autoDirectory != null) {
                // A unique filename avoids overwriting a good backup on a same-minute retry.
                file = autoDirectory.createFile(getAutomaticFilename(prepared.unconfirmedFrozenCount > 0))
            }
            val destination = file?.takeIf { it.isFile }
                ?: throw IllegalStateException(context.stringResource(MR.strings.create_backup_file_error))
            // SAF cannot promise atomic replacement across all providers. Never
            // deliberately truncate an existing backup; require a fresh empty file.
            val existing = context.contentResolver.openBackupInput(destination.uri, caller::ensureActive)
            existing.use {
                if (it.read() != -1) throw IOException("Backup destination is not empty; choose a new file")
            }
            currentCoroutineContext().ensureActive()
            eu.kanade.tachiyomi.data.library.TakimiTimings.measure(
                eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.BACKUP_WRITE,
            ) {
                // KMK -->
                if (destination.uri.scheme == "file") localDestination = rotation.identity(destination.uri)
                context.contentResolver.openBackupOutput(destination.uri, caller::ensureActive).sink().buffer().use {
                    archive.writeTo(it) { caller.ensureActive() }
                }
                // KMK <--
            }
            val fileUri = destination.uri
            // KMK --> Bind subsequent rotation to the file about to be verified.
            val identity = if (autoDirectory == null) {
                null
            } else {
                runCatching {
                    rotation.identity(fileUri)
                }.getOrNull()
            }
            // KMK <--

            // Never prune previous good backups until the new file decodes to the exact prepared payload.
            eu.kanade.tachiyomi.data.library.TakimiTimings.measure(
                eu.kanade.tachiyomi.data.library.TakimiTimings.Metric.BACKUP_VERIFY,
            ) {
                val input = context.contentResolver.openBackupInput(fileUri, caller::ensureActive)
                // KMK --> Bound the verification graph to the producer's current batch, including metadata.
                var entries = 0
                var favorites = 0
                input.use {
                    archive.verifyFragments(it.source(), caller::ensureActive) { bytes ->
                        val decoded = parser.decodeFromByteArray(Backup.serializer(), bytes)
                        entries += decoded.backupManga.size
                        favorites += decoded.backupManga.count { it.favorite }
                    }
                }
                check(entries == prepared.entryCount) { "Backup entry count mismatch" }
                check(favorites == prepared.favoriteCount) { "Backup favorite count mismatch" }
                // KMK <--
            }
            // KMK -->
            unconfirmedFrozenCount = prepared.unconfirmedFrozenCount
            return fileUri to identity
            // KMK <--
        } catch (e: Exception) {
            // KMK --> A writable URI is not proof of ownership. Providers can replace a document
            // after close. Preserve anything ambiguous and report the original export failure.
            runCatching {
                val candidate = file ?: return@runCatching
                // External providers offer no compare-and-delete. Even a verified prefix can
                // belong to an old descriptor after another writer has replaced the document.
                if (candidate.uri.scheme != "file") return@runCatching
                val path = File(candidate.uri.path ?: return@runCatching).canonicalFile
                if (!path.startsWith(context.filesDir.canonicalFile) && !path.startsWith(context.cacheDir.canonicalFile)) {
                    return@runCatching
                }
                val original = localDestination ?: return@runCatching
                val identity = rotation.identity(candidate.uri) ?: return@runCatching
                if (identity.device != original.device || identity.inode != original.inode) return@runCatching
                val truncated = archive.confirmedShortWrite(
                    open = { context.contentResolver.openBackupInput(candidate.uri, caller::ensureActive).source() },
                    checkCancelled = caller::ensureActive,
                )
                caller.ensureActive()
                if (truncated && !rotation.remove(candidate.uri, identity, caller::ensureActive)) {
                    logcat(LogPriority.WARN) { "Incomplete backup retained" }
                }
            }
            // KMK <--
            throw e
        }
    }

    private data class PreparedPayload(val entryCount: Int, val favoriteCount: Int, val unconfirmedFrozenCount: Int)

    /** Keep the export object graph outside the output/verification scope. */
    private suspend fun preparePayload(options: BackupOptions, emit: (ByteArray) -> Unit): PreparedPayload {
        // Portable app settings can reference manga/category IDs even when the
        // library section is disabled. Otherwise avoid loading unused manga.
        val allMangasForBackup = if (options.libraryEntries || options.appSettings) {
            val nonFavoriteManga = if (options.readEntries) mangaRepository.getReadMangaNotInLibrary() else emptyList()
            getFavorites.await() + nonFavoriteManga + getMergedManga.await()
        } else {
            emptyList()
        }
        val initialCategories = if (options.categories || options.appSettings) categoriesBackupCreator() else emptyList()
        val categoryStamp = BackupCategorySnapshotPolicy.stamp(initialCategories)
        val caller = currentCoroutineContext()
        val sourceIds = linkedSetOf<Long>()
        var entryCount = 0
        var favoriteCount = 0
        if (options.libraryEntries) {
            val sessions = ReadingSessionRestorePolicy.SnapshotValidator()
            val categoryLinks = if (options.categories) BackupCategorySnapshotPolicy.LinkValidator(initialCategories) else null
            mangaBackupCreator.forEachBatch(allMangasForBackup, options) { batch ->
                sessions.validate(batch) { caller.ensureActive() }
                categoryLinks?.validate(batch) { caller.ensureActive() }
                batch.forEach { sourceIds.add(it.source) }
                entryCount += batch.size
                favoriteCount += batch.count { it.favorite }
                // KMK -->
                // Emit repeated manga fields before loading the next database batch.
                emit(parser.encodeToByteArray(Backup.serializer(), Backup(backupManga = batch)))
                // KMK <--
                caller.ensureActive()
            }
        }

        if (options.libraryEntries) {
            // KMK -->
            val selected = allMangasForBackup.distinctBy { it.id }
            check(entryCount == selected.size) { "Backup selection count mismatch" }
            check(favoriteCount == selected.count { it.favorite }) {
                "Backup favorite selection changed"
            }
            // KMK <--
        }

        // Preserve the native .tachibk key and format without publishing the payload to preferences.
        var unconfirmedFrozenCount = 0
        val backupAppPrefs = backupAppPreferences(options).let { preferences ->
            if (!options.appSettings) {
                preferences
            } else {
                val (snapshot, count) = TakimiBackupManager.encodeNativeSnapshotWithWarnings(
                    allMangasForBackup,
                    allowUnconfirmedFrozen = options.libraryEntries,
                )
                unconfirmedFrozenCount = count
                preferences.filterNot {
                    TakimiBackupManager.isRegisteredPortablePreference(it.key)
                } + BackupPreference(
                    TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY,
                    StringPreferenceValue(snapshot),
                )
            }
        }

        val backup = Backup(
            // KMK -->
            backupManga = emptyList(),
            // KMK <--
            backupCategories = initialCategories.takeIf { options.categories }.orEmpty(),
            backupSources = sourcesBackupCreator.fromSourceIds(sourceIds),
            backupPreferences = backupAppPrefs,
            backupExtensionStores = backupExtensionStores(options),
            backupSourcePreferences = backupSourcePreferences(options),

            // SY -->
            backupSavedSearches = backupSavedSearches(options),
            // SY <--

            // KMK -->
            backupFeeds = backupFeeds(options),
            // KMK <--
        )

        if (options.categories || options.appSettings) {
            check(BackupCategorySnapshotPolicy.stamp(categoriesBackupCreator()) == categoryStamp) {
                "Categories changed during backup; retry required"
            }
        }
        currentCoroutineContext().ensureActive()
        val metadata = parser.encodeToByteArray(Backup.serializer(), backup)
        if (entryCount == 0 && metadata.isEmpty()) throw IllegalStateException(context.stringResource(MR.strings.empty_backup_error))
        emit(metadata)
        currentCoroutineContext().ensureActive()
        return PreparedPayload(entryCount, favoriteCount, unconfirmedFrozenCount)
    }

    suspend fun backupCategories(options: BackupOptions): List<BackupCategory> {
        if (!options.categories) return emptyList()

        return categoriesBackupCreator()
    }

    // KMK -->
    suspend fun backupMangas(mangas: List<Manga>, options: BackupOptions, forSync: Boolean = false): List<BackupManga> {
        if (!options.libraryEntries) return emptyList()

        return mangaBackupCreator(mangas, options, forSync)
    }
    // KMK <--

    fun backupSources(mangas: List<BackupManga>): List<BackupSource> {
        return sourcesBackupCreator(mangas)
    }

    internal fun backupAppPreferences(options: BackupOptions, forSync: Boolean = false): List<BackupPreference> {
        if (!options.appSettings) return emptyList()

        return preferenceBackupCreator.createApp(includePrivatePreferences = options.privateSettings, forSync = forSync)
    }

    internal suspend fun backupExtensionStores(options: BackupOptions): List<BackupExtensionStore> {
        if (!options.extensionStores) return emptyList()

        return extensionStoresBackupCreator()
    }

    // KMK -->
    suspend fun backupSourcePreferences(options: BackupOptions): List<BackupSourcePreferences> =
        preferenceBackupCreator.createSource(includePrivatePreferences = options.privateSettings, enabled = options.sourceSettings)
    // KMK <--

    // SY -->
    suspend fun backupSavedSearches(options: BackupOptions): List<BackupSavedSearch> {
        if (!options.savedSearchesFeeds) return emptyList()

        return savedSearchBackupCreator()
    }
    // SY <--

    // KMK -->
    /**
     * Backup global Popular/Latest feeds
     */
    suspend fun backupFeeds(options: BackupOptions): List<BackupFeed> {
        if (!options.savedSearchesFeeds) return emptyList()

        return feedBackupCreator()
    }
    // KMK <--

    companion object {
        private const val MAX_AUTO_BACKUPS: Int = 4
        private val FILENAME_REGEX = """${Regex.escape(BuildConfig.APPLICATION_ID)}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}(?:-\d{2}-[a-f0-9]{12})?\.tachibk""".toRegex()

        // KMK -->
        private val PARTIAL_FILENAME_REGEX = """${Regex.escape(BuildConfig.APPLICATION_ID)}_\d{4}-\d{2}-\d{2}_\d{2}-\d{2}-\d{2}-[a-f0-9]{12}-partial\.tachibk""".toRegex()
        private fun getAutomaticFilename(partial: Boolean): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ENGLISH).format(Date())
            val suffix = UUID.randomUUID().toString().replace("-", "").take(12)
            val kind = if (partial) "-partial" else ""
            return "${BuildConfig.APPLICATION_ID}_$date-$suffix$kind.tachibk"
        }
        // KMK <--

        fun getFilename(): String {
            val date = SimpleDateFormat("yyyy-MM-dd_HH-mm", Locale.ENGLISH).format(Date())
            return "${BuildConfig.APPLICATION_ID}_$date.tachibk"
        }
    }
}
