package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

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
        checkCancelled()
        val input = context.contentResolver.openInputStream(uri) ?: throw IOException("Backup input unavailable")
        return input.use { inputStream ->
            val source = inputStream.source().buffer()

            val peeked = source.peek().apply {
                if (!request(2)) throw IOException("Truncated backup header")
            }
            val id1id2 = peeked.readShort()
            val decoded = when (id1id2.toInt()) {
                0x1f8b -> source.gzip().buffer() // 0x1f8b is gzip magic bytes
                MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 -> {
                    throw IOException(context.stringResource(MR.strings.invalid_backup_file_json))
                }
                else -> source
            }.use {
                if (expectedPayload == null) {
                    BoundedBackupPayload.read(it, checkCancelled = checkCancelled)
                } else {
                    // Exact streamed comparison also reads through the gzip trailer.
                    // Parse the already-owned bytes rather than allocating another full payload.
                    BoundedBackupPayload.verifyWritten(it, expectedPayload, checkCancelled)
                    expectedPayload
                }
            }

            checkCancelled()
            try {
                parser.decodeFromByteArray(Backup.serializer(), decoded).also { checkCancelled() }
            } catch (_: SerializationException) {
                throw IOException(context.stringResource(MR.strings.invalid_backup_file_unknown))
            }
        }
    }

    companion object {
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
