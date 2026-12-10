package eu.kanade.tachiyomi.data.library

import android.util.AtomicFile
import androidx.work.Data
import eu.kanade.tachiyomi.util.storage.VerifiedPayloadWriter
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID

// KMK -->
/** Durable input for one WorkRequest. Callers perform all file access on IO. */
internal class LibraryUpdateSelectionStore(filesDir: File) {
    private val directory = File(filesDir, "library_update_requests")

    fun write(requestId: UUID, mangaIds: List<Long>) {
        if (!directory.isDirectory && !directory.mkdirs()) throw IOException("Cannot create library update request storage")
        val atomic = file(requestId)
        val saved = VerifiedPayloadWriter.write(
            encode(mangaIds),
            atomic::startWrite,
            atomic::finishWrite,
            atomic::failWrite,
            atomic::readFully,
        )
        if (!saved) throw IOException("Cannot verify library update request")
    }

    fun read(requestId: UUID): LongArray = decode(file(requestId).readFully())

    fun requests(): List<UUID> {
        if (!directory.exists()) return emptyList()
        val names = directory.list() ?: throw IOException("Cannot list library update requests")
        return names.mapNotNull { name ->
            val baseName = name.removeSuffix(".bak").removeSuffix(".new")
            if (!baseName.endsWith(".bin")) return@mapNotNull null
            val rawId = baseName.removeSuffix(".bin")
            runCatching { UUID.fromString(rawId) }.getOrNull()?.takeIf { it.toString() == rawId }
        }.distinct()
    }

    fun delete(requestId: UUID) = file(requestId).delete()

    private fun file(requestId: UUID) = AtomicFile(File(directory, "$requestId.bin"))

    companion object {
        const val LEGACY_IDS_KEY = "manga_ids"
        const val REQUEST_ID_KEY = "manga_ids_request"
        private const val MAGIC = 0x544B5551
        private const val VERSION = 1
        private const val HEADER_SIZE = Int.SIZE_BYTES * 3

        internal fun encode(mangaIds: List<Long>): ByteArray {
            val ids = mangaIds.distinct()
            require(ids.all { it > 0L }) { "Invalid selected manga ID" }
            val size = Math.addExact(HEADER_SIZE, Math.multiplyExact(ids.size, Long.SIZE_BYTES))
            return ByteBuffer.allocate(size).apply {
                putInt(MAGIC)
                putInt(VERSION)
                putInt(ids.size)
                ids.forEach { putLong(it) }
            }.array()
        }

        internal fun decode(payload: ByteArray): LongArray {
            require(payload.size >= HEADER_SIZE) { "Incomplete library update request" }
            val buffer = ByteBuffer.wrap(payload)
            require(buffer.int == MAGIC && buffer.int == VERSION) { "Unsupported library update request" }
            val count = buffer.int
            require(count >= 0 && (payload.size - HEADER_SIZE).toLong() == count.toLong() * Long.SIZE_BYTES) {
                "Incomplete library update selection"
            }
            val ids = LongArray(count) { buffer.long }
            require(ids.all { it > 0L } && ids.toSet().size == ids.size) { "Invalid library update selection" }
            return ids
        }

        /** A present request reference must resolve, even if legacy IDs are also present. */
        internal fun resolve(input: Data, workerId: UUID, read: (UUID) -> LongArray): Set<Long>? {
            if (REQUEST_ID_KEY in input.keyValueMap) {
                require(input.getString(REQUEST_ID_KEY) == workerId.toString()) { "Invalid library update request reference" }
                return read(workerId).toSet()
            }
            // Older global requests included a null value; an empty array was an explicit selection.
            if (input.keyValueMap[LEGACY_IDS_KEY] == null) return null
            return requireNotNull(input.getLongArray(LEGACY_IDS_KEY)) { "Invalid inline library update selection" }.toSet()
        }
    }
}
// KMK <--
