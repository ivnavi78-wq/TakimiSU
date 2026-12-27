package eu.kanade.tachiyomi.data.backup

import android.content.Context
import android.net.Uri
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import kotlinx.serialization.SerializationException
import kotlinx.serialization.protobuf.ProtoBuf
import okio.BufferedSource
import okio.HashingSource
import okio.buffer
import okio.gzip
import okio.source
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.UUID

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
            // KMK -->
            if (expectedPayload == null) {
                decodeSource(source, null, checkCancelled)
            } else {
                // Reading through the trailer verifies gzip integrity before reusing the caller's bytes.
                BoundedBackupPayload.verifyWritten(source, expectedPayload, checkCancelled)
                decodeChecked(checkCancelled) { parser.decodeFromByteArray(Backup.serializer(), expectedPayload) }
            }
            // KMK <--
        }
    }

    // KMK -->
    /** Bind the user's preview to the uncompressed bytes, independent of container metadata. */
    internal fun decodePreview(uri: Uri, checkCancelled: () -> Unit = {}): Pair<Backup, String> =
        withPayload(uri, checkCancelled) { decodeAndHash(it, null, checkCancelled) }

    private fun decodeAndHash(
        source: BufferedSource,
        stagedSize: Long?,
        checkCancelled: () -> Unit,
    ): Pair<Backup, String> {
        val hashed = HashingSource.sha256(source)
        val backup = decodeSource(hashed.buffer(), stagedSize, checkCancelled)
        return backup to hashed.hash.hex()
    }

    /** Never infer trust from the URI scheme or a size reported by an external provider. */
    internal fun decodeStaged(id: UUID, checkCancelled: () -> Unit): Backup =
        decodeStaged(id, null, checkCancelled)

    internal fun decodeStaged(id: UUID, expectedDigest: String?, checkCancelled: () -> Unit): Backup =
        decodeStagedSnapshot(id, expectedDigest, checkCancelled).first

    internal fun decodeStagedSnapshot(id: UUID, expectedDigest: String?, checkCancelled: () -> Unit): Pair<Backup, String> {
        checkCancelled()
        val input = RestoreInputStore(context).file(id).inputStream()
        return input.source().buffer().use { source ->
            val size = input.channel.size()
            if (size !in 1L..BoundedBackupPayload.MAX_BYTES) throw IOException("Invalid staged backup size")
            withPayload(source, size) { payload, rawSize ->
                decodeAndHash(payload, rawSize, checkCancelled).also { (_, digest) ->
                    if (expectedDigest != null && digest != expectedDigest) throw IOException("Staged backup changed")
                }
            }
        }
    }

    private fun decodeSource(source: BufferedSource, stagedSize: Long?, checkCancelled: () -> Unit): Backup =
        decodeChecked(checkCancelled) {
            NativeBackupReader.decode(source, parser, stagedSize = stagedSize, checkCancelled = checkCancelled)
        }

    private inline fun decodeChecked(checkCancelled: () -> Unit, decode: () -> Backup): Backup {
        checkCancelled()
        return try {
            decode().also { checkCancelled() }
        } catch (_: SerializationException) {
            throw InvalidBackupPayload(context.stringResource(MR.strings.invalid_backup_file_unknown))
        }
    }

    internal fun <T> withPayload(uri: Uri, checkCancelled: () -> Unit, block: (BufferedSource) -> T): T {
        checkCancelled()
        val input = context.contentResolver.openBackupInput(uri, checkCancelled)
        return input.source().buffer().use { source ->
            withPayload(source, null) { payload, _ -> block(payload) }
        }
    }

    private fun <T> withPayload(source: BufferedSource, rawSize: Long?, block: (BufferedSource, Long?) -> T): T {
        val prefix = source.peek()
        if (!prefix.request(2)) throw InvalidBackupPayload("Truncated backup header")
        return when (prefix.readShort().toInt()) {
            // A compressed file's length says nothing about its decoded size.
            0x1f8b -> source.gzip().buffer().use { block(it, null) }
            MAGIC_JSON_SIGNATURE1, MAGIC_JSON_SIGNATURE2, MAGIC_JSON_SIGNATURE3 ->
                throw InvalidBackupPayload(context.stringResource(MR.strings.invalid_backup_file_json))
            else -> block(source, rawSize)
        }
    }
    // KMK <--

    companion object {
        private const val MAGIC_JSON_SIGNATURE1 = 0x7b7d // `{}`
        private const val MAGIC_JSON_SIGNATURE2 = 0x7b22 // `{"`
        private const val MAGIC_JSON_SIGNATURE3 = 0x7b0a // `{\n`
    }
}
