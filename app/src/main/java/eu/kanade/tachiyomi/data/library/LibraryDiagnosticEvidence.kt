package eu.kanade.tachiyomi.data.library

import android.content.Context
import eu.kanade.tachiyomi.network.SourceFailureSignal
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import tachiyomi.data.DatabaseHandler
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

// KMK --> Only on explicit report preview. These are independent snapshots, never attributed to a run.
internal object LibraryDiagnosticEvidence {
    suspend fun collect(context: Context): JSONObject {
        val journal = optional {
            val groups = Injekt.get<DatabaseHandler>().awaitList {
                libraryUpdateErrorQueries.diagnosticErrorCounts { message, count ->
                    SourceFailureSignal.journalReason(message) to count.toInt()
                }
            }
            groups.groupingBy { it.first }.fold(0) { sum, group -> sum + group.second }
        }
        val frozen = optional { TakimiV21Coordinator.frozenReviewCounts() }
        val cached = optional {
            val directory = context.externalCacheDir ?: return@optional null
            val file = File(directory, "komikku_restore_error.txt")
            if (!file.isFile) return@optional null
            val bytes = file.inputStream().use { it.readNBytes(65537) }
            if (bytes.size > 65536) return@optional null
            restoreReasons(bytes.toString(Charsets.UTF_8))
        }
        return JSONObject()
            .put("app_jobs_at_preview", optional { PendingJobDiagnostics.collect(context) } ?: JSONObject.NULL)
            .put("favorite_error_journal", journal?.let { JSONObject(it) } ?: JSONObject.NULL)
            .put("unconfirmed_frozen", frozen?.let { JSONObject(it) } ?: JSONObject.NULL)
            .put("cached_restore_log_not_linked_to_run", cached?.let { JSONObject(it) } ?: JSONObject.NULL)
    }

    private suspend fun <T> optional(block: suspend () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    internal fun restoreReasons(text: String): Map<String, Int> = text.lineSequence()
        .filter { it.startsWith("[") && "] " in it }
        .map { line ->
            val message = line.substringAfter("] ")
            when {
                message == "Portable metadata: state" -> "portable_state"
                message.startsWith("Portable metadata decode: ") -> "portable_decode"
                message.startsWith("Portable metadata: ") -> "portable_apply"
                message.startsWith("Library schedule: ") -> "library_schedule"
                message.startsWith("Library entry: ") -> "library_entry"
                message == "App preference: failed" -> "app_preference"
                message == "Source preference: failed" -> "source_preference"
                message.startsWith("Extension store: ") -> "extension_store"
                message.startsWith("TakimiSU: legacy local-ID metadata") -> "legacy_local_metadata"
                else -> "unclassified"
            }
        }.groupingBy { it }.eachCount()
}
// KMK <--
