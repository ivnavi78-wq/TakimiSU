package eu.kanade.tachiyomi.data.backup.restore

import android.util.AtomicFile
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.storage.writeVerified
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.util.UUID

// KMK -->
/** A request can only skip an unbroken prefix of successful sections of the same snapshot. */
@Serializable
internal data class RestoreRecord(
    val version: Int,
    val request: String,
    val database: String,
    val digest: String,
    val selections: List<Boolean>,
    val sync: Boolean,
    val completed: List<String>,
) {
    fun validateFor(expected: RestoreRecord) {
        check(copy(completed = emptyList()) == expected) { "Restore request changed" }
        val options = RestoreOptions.fromBooleanArray(selections.toBooleanArray())
        val plan = buildList {
            if (options.categories) add("categories")
            if (options.libraryEntries && !sync) add("library")
            if (options.savedSearchesFeeds) add("feeds")
            if (options.appSettings) add("app_settings")
            if (options.sourceSettings) add("source_settings")
            if (options.libraryEntries && sync) add("library")
            if (options.extensionStores) add("extension_stores")
            if (options.appSettings && !sync && "portable_apply" in completed) add("portable_apply")
            if (options.appSettings) add("schedule")
        }
        check(completed == plan.take(completed.size)) { "Inconsistent restore checkpoint" }
    }
}

internal class RestoreCheckpoint private constructor(
    private val file: AtomicFile,
    private var record: RestoreRecord,
) {
    val hasLibrary: Boolean get() = "library" in record.completed
    private var cursor = 0

    fun skip(section: String): Boolean {
        val next = record.completed.getOrNull(cursor) ?: return false
        check(next == section) { "Restore order changed" }
        cursor++
        return true
    }

    suspend fun commit(section: String) {
        val updated = record.copy(completed = record.completed + section)
        file.writeVerified(Json.encodeToString(RestoreRecord.serializer(), updated).encodeToByteArray())
        record = updated
        cursor++
        if (BuildConfig.DEBUG) afterCommit?.invoke(UUID.fromString(record.request), section)
    }

    companion object {
        // Only the instrumented build can suspend a worker at a durable boundary.
        @Volatile
        internal var afterCommit: (suspend (UUID, String) -> Unit)? = null

        fun open(
            file: AtomicFile,
            id: UUID,
            owner: String,
            digest: String,
            options: RestoreOptions,
            sync: Boolean,
            requireExisting: Boolean,
        ): RestoreCheckpoint {
            val expected = RestoreRecord(1, id.toString(), owner, digest, options.asBooleanArray().toList(), sync, emptyList())
            val record = if (file.baseFile.exists() || java.io.File(file.baseFile.path + ".bak").exists()) {
                file.openRead().use {
                    check(it.channel.size() in 1..4096L)
                    Json.decodeFromString(RestoreRecord.serializer(), it.readBytes().decodeToString())
                }.also { it.validateFor(expected) }
            } else {
                check(!requireExisting) { "Missing legacy restore checkpoint" }
                file.writeVerified(Json.encodeToString(RestoreRecord.serializer(), expected).encodeToByteArray())
                expected
            }
            return RestoreCheckpoint(file, record)
        }
    }
}
// KMK <--
