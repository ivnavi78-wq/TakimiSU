package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.restore.portablePayload
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import kotlinx.coroutines.CancellationException
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class BackupFileValidator(
    private val context: Context,

    private val sourceManager: SourceManager = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
) {

    /**
     * Checks for critical backup file data.
     *
     * @return List of missing sources or missing trackers.
     */
    fun validate(uri: Uri, checkCancelled: () -> Unit = {}): Results =
        validateInternal(uri, null, checkCancelled)

    internal fun validateWritten(uri: Uri, expectedPayload: ByteArray, checkCancelled: () -> Unit = {}): Results =
        validateInternal(uri, expectedPayload, checkCancelled)

    private fun validateInternal(uri: Uri, expectedPayload: ByteArray?, checkCancelled: () -> Unit): Results {
        // KMK -->
        val (backup, digest) = try {
            val decoder = BackupDecoder(context)
            if (expectedPayload == null) {
                decoder.decodePreview(uri, checkCancelled)
            } else {
                decoder.decodeWritten(uri, expectedPayload, checkCancelled) to null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw IllegalStateException(e)
        }

        // KMK <--
        val sources = backup.backupSources.associate { it.sourceId to it.name }
        val missingSources = sources
            .filter { sourceManager.get(it.key) == null }
            .values.map {
                val id = it.toLongOrNull()
                if (id == null) {
                    it
                } else {
                    sourceManager.getOrStub(id).toString()
                }
            }
            .distinct()
            .sorted()

        val trackers = backup.backupManga
            .flatMap { it.tracking }
            .map { it.syncId }
            .distinct()
        val missingTrackers = trackers
            .mapNotNull { trackerManager.get(it.toLong()) }
            .filter { !it.isLoggedIn }
            .map { it.name }
            .sorted()

        // KMK --> Reuse the decoded file. A damaged optional notice cannot block native library recovery.
        checkCancelled()
        val omitted = previewFrozenOmissions(backup.backupPreferences)
        checkCancelled()
        return Results(missingSources, missingTrackers, omitted, digest)
        // KMK <--
    }

    data class Results(
        val missingSources: List<String>,
        val missingTrackers: List<String>,
        // KMK --> Null means that the optional notice could not be read.
        val omittedFrozen: Int? = 0,
        val payloadDigest: String? = null,
        // KMK <--
    )
}

// KMK -->
internal fun previewFrozenOmissions(preferences: List<BackupPreference>): Int? = try {
    portablePayload(preferences)?.let(TakimiBackupManager::previewOmittedFrozen) ?: 0
} catch (e: CancellationException) {
    throw e
} catch (_: Exception) {
    null
}
// KMK <--
