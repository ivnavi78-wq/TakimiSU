package tachiyomi.data.manga

import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.model.CustomMangaInfo
import java.io.File
import java.security.MessageDigest
import java.util.UUID

// KMK -->
/** One active outer write transaction for this document. No database calls under the file lock. */
internal class EditRestoreJournal(private val base: File) {
    private val file = AtomicFile(File(base.path + ".restore"))
    private val staged = File(file.baseFile.path + ".new")
    private val legacy = File(file.baseFile.path + ".bak")
    private val owner = AtomicFile(File(base.path + ".owner"))

    // Keep the binding separate so older readers still understand the entire edits.json document.
    // This file is created exactly once. Never replace a binding from a different library.
    fun hasOwner(databaseId: String?): Boolean {
        val path = owner.baseFile
        val candidate = File(path.path + ".new")
        val names = checkNotNull(path.parentFile?.list())
        check(path.name + ".bak" !in names)
        if (candidate.name in names) {
            // A crash between sync and rename is recoverable only with a complete matching identity.
            check(path.name !in names && candidate.matchesOwner(databaseId))
            check(candidate.renameTo(path))
        } else if (path.name !in names) {
            return false
        }
        check(path.matchesOwner(databaseId)) { "Custom metadata belongs to another library" }
        return true
    }

    private fun File.matchesOwner(databaseId: String?) =
        databaseId != null && isFile && length() == 32L && readBytes().contentEquals(databaseId.encodeToByteArray())

    fun bind(databaseId: String) {
        if (hasOwner(databaseId)) return
        write(owner, databaseId.encodeToByteArray())
        check(hasOwner(databaseId))
    }

    @Serializable
    data class Snapshot(val fields: CustomMangaRepositoryImpl.MangaJson, val clock: Long) {
        fun value(): CustomMangaInfo {
            require(clock in 0..253402300799999L)
            return fields.toManga().copy(modifiedAtMillis = clock)
        }
    }

    @Serializable
    data class Entry(
        val before: String,
        val after: String,
        val originalMissing: Boolean,
        val previous: Snapshot?,
        val selected: Snapshot,
        val version: Int,
    ) {
        fun validate() {
            require(version == 1 && before != after)
            require(before.isNotBlank() && after.isNotBlank())
            val value = selected.value()
            require(value.id > 0 && value != previous?.value())
            require(previous == null || (!originalMissing && previous.value().id == value.id))
        }
    }

    @Serializable
    private data class Document(val payload: String, val checksum: List<Byte>)

    private fun checksum(value: String) = MessageDigest.getInstance("SHA-256").digest(value.encodeToByteArray()).toList()

    fun read(): Entry? {
        val names = checkNotNull(file.baseFile.parentFile?.list())
        check(legacy.name !in names)
        if (file.baseFile.name !in names) {
            // A staged journal cannot have authorized a write. Preserve it for inspection.
            if (staged.name in names) preserve(staged)
            return null
        }
        check(staged.name !in names)
        val raw = file.baseFile.readBytes().decodeToString(throwOnInvalidSequence = true)
        val document = Json.decodeFromString<Document>(raw)
        check(checksum(document.payload) == document.checksum)
        return Json.decodeFromString<Entry>(document.payload).also { it.validate() }
    }

    private fun preserve(path: File) {
        val target = File(path.path + ".interrupted-" + UUID.randomUUID())
        check(path.isFile && !target.exists() && path.renameTo(target))
    }

    fun protectInterruptedFirstWrite(entry: Entry, receipt: String) {
        if (!entry.originalMissing || receipt != entry.before || base.exists()) return
        val candidate = File(base.path + ".new")
        if (candidate.exists()) preserve(candidate)
    }

    fun prepare(entry: Entry) {
        entry.validate()
        check(read() == null)
        val payload = Json.encodeToString(entry)
        write(file, Json.encodeToString(Document(payload, checksum(payload))).encodeToByteArray())
        check(read() == entry)
    }

    private fun write(file: AtomicFile, bytes: ByteArray) {
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } catch (failure: Exception) {
            file.failWrite(stream)
            throw failure
        }
        file.finishWrite(stream)
        check(file.baseFile.readBytes().contentEquals(bytes))
    }

    fun finish(entry: Entry) {
        check(read() == entry)
        check(file.baseFile.delete())
    }
}
// KMK <--
