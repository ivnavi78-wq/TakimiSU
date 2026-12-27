package eu.kanade.tachiyomi.data.backup.restore

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.work.WorkInfo
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BoundedBackupPayload
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okio.HashingSink
import okio.buffer
import okio.sink
import java.io.File
import java.io.IOException
import java.util.UUID

// KMK -->
/** Every queued request owns its bytes, even if the provider keeps granting access to a mutable URI. */
internal class RestoreInputStore(
    private val context: Context,
    private val freeBytes: (File) -> Long = { it.usableSpace },
) {
    private val directory = File(context.noBackupFilesDir, "restore-input")

    fun file(id: UUID) = File(directory, id.toString())

    fun progress(id: UUID) = AtomicFile(File(directory, "$id.progress"))

    fun remove(id: UUID) {
        file(id).delete()
        progress(id).delete()
    }

    suspend fun stage(id: UUID, uri: Uri, expectedDigest: String? = null): String {
        val caller = currentCoroutineContext()
        check(directory.mkdirs() || directory.isDirectory) { "Restore storage unavailable" }
        val file = file(id)
        check(file.createNewFile()) { "Restore input already exists" }
        try {
            return BackupDecoder(context).withPayload(uri, caller::ensureActive) { source ->
                file.outputStream().use { stream ->
                    val hashed = HashingSink.sha256(stream.sink())
                    hashed.buffer().use { output ->
                        var copied = 0L
                        // Never budget from the provider's reported or compressed size.
                        val available = freeBytes(file).coerceAtLeast(0L)
                        val budget = minOf(BoundedBackupPayload.MAX_BYTES, available)
                        while (true) {
                            caller.ensureActive()
                            val n = source.read(output.buffer, minOf(8192L, budget - copied + 1))
                            if (n == -1L) break
                            if (n == 0L || copied + n > BoundedBackupPayload.MAX_BYTES) throw IOException("Invalid backup payload size")
                            if (copied + n > available) throw IOException("Insufficient restore storage")
                            copied += n
                            output.emitCompleteSegments()
                        }
                        if (copied == 0L) throw IOException("Empty backup payload")
                        output.flush()
                        val digest = hashed.hash.hex()
                        if (expectedDigest != null && digest != expectedDigest) throw IOException("Backup changed since preview")
                        caller.ensureActive()
                        stream.fd.sync()
                        digest
                    }
                }
            }
        } catch (error: Throwable) {
            file.delete()
            throw error
        }
    }

    /** Called inside the admission mutex, including after an interrupted copy or cancelled queued request. */
    suspend fun prune(state: suspend (UUID) -> WorkInfo.State?) {
        val ids = directory.listFiles().orEmpty().mapNotNull { entry ->
            val id = runCatching { UUID.fromString(entry.name.substringBefore('.')) }.getOrNull() ?: return@mapNotNull null
            id.takeIf { entry.name in setOf("$id", "$id.progress", "$id.progress.bak", "$id.progress.new") }
        }
        for (id in ids.distinct()) {
            if (state(id)?.isFinished != false) remove(id)
        }
    }
}
// KMK <--
