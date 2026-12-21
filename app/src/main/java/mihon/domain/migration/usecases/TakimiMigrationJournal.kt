package mihon.domain.migration.usecases

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.model.Manga
import java.io.File

/** Local recovery evidence; never automatically replay network or destructive operations. */
object TakimiMigrationJournal {
    @Serializable
    data class Identity(val id: Long, val source: Long, val url: String) {
        fun matches(manga: Manga): Boolean = id == manga.id && source == manga.source && url == manga.url
    }

    @Serializable
    enum class Stage { PREPARING, DESTINATION_SAVED, METADATA_SAVED, BRIDGE_SAVED, ORIGINAL_REMOVED }

    @Serializable
    data class Entry(
        val original: Identity,
        val destination: Identity,
        val replace: Boolean,
        val flags: Int,
        val originalDateAdded: Long,
        val originalFavorite: Boolean,
        val stage: Stage = Stage.PREPARING,
        val originalBridge: eu.kanade.tachiyomi.ui.manga.ChapterBridgeLink? = null,
        // Empty/null defaults preserve recovery of existing journals.
        val operationId: String = "",
        val destinationFavoriteBefore: Boolean? = null,
        val destinationDateAddedBefore: Long? = null,
        val destinationDateAddedAfter: Long? = null,
        // KMK --> Present only when the final checkpoint is verified before committing the SQL removal.
        val originalRevision: Long? = null,
        // Recorded after writes to the destination have finished, never inferred at restart.
        val destinationRevision: Long? = null,
        // KMK <--
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val lock = Any()
    private var file: AtomicFile? = null
    private var loaded = false
    private var entries = emptyList<Entry>()

    fun init(context: Context) = synchronized(lock) {
        if (loaded) return@synchronized
        val path = File(context.applicationContext.filesDir, "takimisu_migration_journal.json")
        // KMK -->
        file = AtomicFile(path)
        val snapshot = readSnapshot(path)
        entries = snapshot.orEmpty()
        loaded = snapshot != null
    }

    /** A missing journal is empty only when none of its recovery files exist. */
    internal fun readSnapshot(path: File): List<Entry>? =
        try {
            val bytes = AtomicFile(path).readFully()
            val parsed = json.decodeFromString<List<Entry>>(bytes.toString(Charsets.UTF_8))
            require(validEntries(parsed)) { "Invalid or overlapping migration journal entries" }
            parsed
        } catch (e: java.io.FileNotFoundException) {
            val names = path.parentFile?.list()
            emptyList<Entry>().takeIf {
                names != null && names.none { it == path.name || it == path.name + ".bak" || it == path.name + ".new" }
            }
        } catch (e: Exception) {
            Log.e("TakimiMigrationJournal", "Cannot read migration journal")
            null
        }
    // KMK <--

    private fun validEntry(entry: Entry): Boolean =
        entry.original.id > 0 && entry.destination.id > 0 &&
            entry.original.id != entry.destination.id &&
            entry.original.url.isNotBlank() && entry.destination.url.isNotBlank() &&
            entry.originalDateAdded >= 0L &&
            // KMK -->
            (entry.originalRevision == null || (entry.originalRevision in 0L until Long.MAX_VALUE && entry.operationId.isNotBlank())) &&
            (
                entry.destinationRevision == null ||
                    (entry.stage != Stage.PREPARING && entry.originalRevision != null && entry.destinationRevision >= 0L)
                ) &&
            // KMK <--
            (
                entry.operationId.isEmpty() || (
                    entry.operationId.length <= 64 &&
                        entry.destinationFavoriteBefore != null && entry.destinationDateAddedBefore != null &&
                        entry.destinationDateAddedBefore >= 0L && entry.destinationDateAddedAfter != null &&
                        entry.destinationDateAddedAfter >= 0L
                    )
                ) &&
            (
                entry.originalBridge?.let {
                    it.primaryMangaId == entry.original.id && it.bridgeMangaId > 0L &&
                        it.bridgeMangaId != it.primaryMangaId && it.bridgeUrl.isNotBlank()
                } != false
                )

    internal fun validEntries(candidate: List<Entry>): Boolean =
        candidate.all(::validEntry) &&
            candidate.map { it.operationId }.filter { it.isNotEmpty() }.let { it.size == it.distinct().size } &&
            candidate.flatMap { it.affectedIds() }.let { ids ->
                ids.size == ids.distinct().size
            }

    data class RecoveryStatus(val available: Boolean, val pendingCount: Int?)

    /** A failed read is not evidence that there are no interrupted operations. */
    fun recoveryStatus(): RecoveryStatus = synchronized(lock) {
        RecoveryStatus(loaded, entries.size.takeIf { loaded })
    }

    fun pending(): List<Entry> = synchronized(lock) { if (loaded) entries.toList() else emptyList() }

    private fun Entry.affectedIds(): Set<Long> =
        setOfNotNull(original.id, destination.id, originalBridge?.bridgeMangaId)

    internal fun permitsChange(available: Boolean, pending: List<Entry>, mangaIds: LongArray): Boolean =
        available && pending.none { entry -> mangaIds.any { it in entry.affectedIds() } }

    /** Unknown journal state or an interrupted operation blocks new ownership mutations. */
    fun permitsBridgeChange(vararg mangaIds: Long): Boolean = synchronized(lock) {
        permitsChange(loaded, entries, mangaIds)
    }

    /** Keep journal admission and the short, non-suspending graph mutation ordered. */
    fun commitBridgeChangeIfPermitted(vararg mangaIds: Long, commit: () -> Boolean): Boolean = synchronized(lock) {
        permitsBridgeChange(*mangaIds) && commit()
    }

    fun canStart(originalId: Long, destinationId: Long): Boolean = synchronized(lock) {
        originalId > 0 && destinationId > 0 && originalId != destinationId &&
            permitsBridgeChange(originalId, destinationId)
    }

    fun begin(entry: Entry): Boolean = synchronized(lock) {
        if (!loaded || !validEntry(entry) || entry.stage != Stage.PREPARING) return@synchronized false
        val related = entries.filter { it.affectedIds().intersect(entry.affectedIds()).isNotEmpty() }
        if (related.isNotEmpty() || !validEntries(entries + entry)) return@synchronized false
        // Registration/removal/completion acquire this journal monitor first.
        // Refuse a snapshot captured before another ownership mutation.
        if (!eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.isStorageAvailable() ||
            eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore.getLinkForPrimary(entry.original.id) != entry.originalBridge
        ) {
            return@synchronized false
        }
        persist(entries + entry)
    }

    // KMK -->
    internal fun nextCheckpoint(
        current: List<Entry>,
        entry: Entry,
        stage: Stage,
        destinationRevision: Long? = null,
    ): List<Entry>? {
        if (entry !in current || stage.ordinal != entry.stage.ordinal + 1) return null
        if (entry.originalRevision != null && stage == Stage.DESTINATION_SAVED) {
            if (destinationRevision == null || destinationRevision < 0L) return null
        } else if (destinationRevision != null) {
            return null
        }
        val next = entry.copy(stage = stage, destinationRevision = destinationRevision ?: entry.destinationRevision)
        return current.map { if (it == entry) next else it }
    }
    // KMK <--

    internal fun withoutCheckpoint(current: List<Entry>, entry: Entry): List<Entry>? =
        if (entry in current) current - entry else null

    // KMK -->
    fun advance(entry: Entry, stage: Stage, destinationRevision: Long? = null): Entry? = synchronized(lock) {
        if (!loaded) return@synchronized null
        val next = nextCheckpoint(entries, entry, stage, destinationRevision) ?: return@synchronized null
        if (persist(next)) next.single { it.original.id == entry.original.id } else null
    }
    // KMK <--

    fun finish(entry: Entry): Boolean = synchronized(lock) {
        if (!loaded) return@synchronized false
        val next = withoutCheckpoint(entries, entry) ?: return@synchronized false
        persist(next)
    }

    private fun persist(next: List<Entry>): Boolean {
        val atomic = file ?: return false
        if (!loaded) return false
        return try {
            val payload = json.encodeToString(next).toByteArray(Charsets.UTF_8)
            if (!eu.kanade.tachiyomi.util.storage.VerifiedPayloadWriter.write(
                    payload,
                    atomic::startWrite,
                    atomic::finishWrite,
                    atomic::failWrite,
                    atomic::readFully,
                )
            ) {
                loaded = false
                Log.e("TakimiMigrationJournal", "Migration checkpoint verification failed")
                return false
            }
            entries = next
            true
        } catch (e: Exception) {
            loaded = false
            Log.e("TakimiMigrationJournal", "Cannot save migration journal")
            false
        }
    }
}
