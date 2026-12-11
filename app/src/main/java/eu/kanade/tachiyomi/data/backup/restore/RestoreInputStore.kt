package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.util.UUID

// KMK -->
/** A transient provider grant is owned by the activity. The queued request owns a private file. */
internal class RestoreInputStore(private val context: Context) {
    private val directory = File(context.noBackupFilesDir, "restore-input")

    fun file(id: UUID) = File(directory, id.toString())

    suspend fun stage(id: UUID, uri: Uri) {
        val caller = currentCoroutineContext()
        check(directory.mkdirs() || directory.isDirectory) { "Restore storage unavailable" }
        val file = file(id)
        check(file.createNewFile()) { "Restore input already exists" }
        try {
            BackupDecoder(context).withPayload(uri, caller::ensureActive) { source ->
                file.sink().buffer().use { output ->
                    var copied = 0L
                    while (true) {
                        caller.ensureActive()
                        val n = source.read(output.buffer, minOf(8192L, BoundedBackupPayload.MAX_BYTES - copied + 1))
                        if (n == -1L) break
                        if (n == 0L || copied + n > BoundedBackupPayload.MAX_BYTES) throw IOException("Invalid backup payload size")
                        copied += n
                        output.emitCompleteSegments()
                    }
                    if (copied == 0L) throw IOException("Empty backup payload")
                }
            }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    /** Called inside the admission mutex, including after an interrupted copy or cancelled queued request. */
    suspend fun prune(state: suspend (UUID) -> WorkInfo.State?) {
        for (file in directory.listFiles().orEmpty()) {
            val id = runCatching { UUID.fromString(file.name) }.getOrNull() ?: continue
            if (state(id)?.isFinished != false) file.delete()
        }
    }
}
// KMK <--
