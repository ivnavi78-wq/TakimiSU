package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.BufferedSource
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

// KMK --> Distinguish malformed content from a document provider read failure.
internal class InvalidBackupPayload(message: String) : IOException(message)
// KMK <--

class BackupDecoder(
    private val context: Context,
    private val parser: ProtoBuf = Injekt.get(),
) {
    /**
     * Decode a potentially-gzipped backup.
     */
    fun decode(uri: Uri, checkCancelled: () -> Unit = {}): Backup =
        decodeInternal(uri, null, checkCancelled)

    internal fun decodeWritten(uri: Uri, expectedPayload: ByteArray, checkCancelled: () -> Unit = {}): Backup =
        decodeInternal(uri, expectedPayload, checkCancelled)

    private fun decodeInternal(uri: Uri, expectedPayload: ByteArray?, checkCancelled: () -> Unit): Backup {
        return withPayload(uri, checkCancelled) { source ->
            val decoded = if (expectedPayload == null) {
                BoundedBackupPayload.read(source, checkCancelled = checkCancelled)
            } else {
                // Reading through the trailer verifies gzip integrity before reusing the caller's bytes.
                BoundedBackupPayload.verifyWritten(source, expectedPayload, checkCancelled)
                expectedPayload
            }

            checkCancelled()
            try {
                parser.decodeFromByteArray(Backup.serializer(), decoded).also { checkCancelled() }
            } catch (_: SerializationException) {
                throw InvalidBackupPayload(context.stringResource(MR.strings.invalid_backup_file_unknown))
            }
        }
    }

    // KMK --> Share format detection with the temporary document handoff to WorkManager.
    internal fun <T> withPayload(uri: Uri, checkCancelled: () -> Unit, block: (BufferedSource) -> T): T {
        checkCancelled()
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Backup input unavailable")
        return input.source().buffer().use { source ->
            val prefix = source.peek()
            if (!prefix.request(2)) throw InvalidBackupPayload("Truncated backup header")
            when (prefix.readShort().toInt()) {
                0x1f8b -> source.gzip().buffer().use(block)
                MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 ->
                    throw InvalidBackupPayload(context.stringResource(MR.strings.invalid_backup_file_json))
                else -> block(source)
            }
        }
    }
    // KMK <--

    companion object {
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
