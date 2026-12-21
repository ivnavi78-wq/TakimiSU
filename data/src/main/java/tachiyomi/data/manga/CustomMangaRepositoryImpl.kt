package tachiyomi.data.manga

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import java.io.File
import java.io.InputStream
import java.security.MessageDigest

class CustomMangaRepositoryImpl(context: Context) : CustomMangaRepository {
    // KMK --> An unavailable external directory must never resolve to a relative edits.json.
    private val editJson = try {
        context.getExternalFilesDir(null)?.let { AtomicFile(File(it, "edits.json")) }
    } catch (_: SecurityException) {
        null
    }
    private var savedDigest: ByteArray? = null

    @Volatile
    private var storageReadable = true
    private var customMangaMap = synchronized(lock) { fetchCustomData() }

    // SQLite may reuse a deleted INTEGER PRIMARY KEY. Keep even cleared revisions reserved.
    @Volatile
    private var reservedId = customMangaMap.keys.maxOrNull()?.coerceAtLeast(0L) ?: 0L

    override fun highestReservedId(): Long? = if (storageReadable) reservedId else null

    override fun get(mangaId: Long) = synchronized(lock) { customMangaMap[mangaId]?.takeIf { it.hasEdits } }

    override fun getStrict(mangaId: Long) = getRevisionStrict(mangaId)?.takeIf { it.hasEdits }

    override fun getRevisionStrict(mangaId: Long): CustomMangaInfo? = synchronized(lock) {
        check(storageReadable) { "Custom manga metadata could not be read" }
        customMangaMap[mangaId]
    }

    override fun restoreRevision(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean =
        synchronized(lock) {
            if (getRevisionStrict(replacement.id) != expected) return@synchronized false
            if (expected != replacement) persist(replacement)
            true
        }
    // KMK <--

    override fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean =
        synchronized(lock) {
            check(storageReadable) { "Custom manga metadata could not be read" }
            // KMK -->
            if (get(replacement.id) != expected) return@synchronized false
            // KMK <--
            set(replacement)
            true
        }

    // KMK -->
    private fun fetchCustomData(): Map<Long, CustomMangaInfo> {
        return try {
            val file = checkNotNull(editJson)
            val base = file.baseFile
            val parent = checkNotNull(base.parentFile)
            check(parent.isDirectory && parent.canRead())
            val legacy = File(base.path + ".bak")
            val staged = File(base.path + ".new")
            if (!legacy.exists() && !base.exists()) {
                // The only copy of an interrupted first write must not be truncated.
                val names = checkNotNull(parent.list())
                check(names.none { it == base.name || it == legacy.name || it == staged.name })
                return emptyMap()
            }
            // openRead can replace the base with .bak and discard .new. Validate the
            // committed candidate first, so malformed recovery data never destroys it.
            val candidate = if (legacy.exists()) legacy else base
            val bytes = candidate.readBytes()
            val result = decodeEdits(bytes)
            if (candidate == legacy && base.exists()) {
                val current = base.readBytes()
                if (!current.contentEquals(bytes)) {
                    // Do not choose between two intact, different documents, including future formats.
                    val other = runCatching { Json.parseToJsonElement(current.decodeToString()) }.getOrNull()
                    check(other !is JsonObject && other !is JsonArray)
                }
            }
            if (legacy.exists() || staged.exists()) {
                file.openRead().use { verifyBytes(it, bytes) }
            }
            savedDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
            result
        } catch (_: Exception) {
            storageReadable = false
            emptyMap()
        }
    }

    private fun decodeEdits(bytes: ByteArray): Map<Long, CustomMangaInfo> {
        val json = Json.decodeFromString<MangaList>(bytes.decodeToString(throwOnInvalidSequence = true))
        val stored = json.mangas.orEmpty()
        val result = mutableMapOf<Long, CustomMangaInfo>()
        var revisions: List<Revision>? = null
        for (entry in stored) {
            val id = entry.id
            if (id == null) {
                val payload = checkNotNull(entry.description)
                check(revisions == null && entry == MangaJson(title = REVISION_TAG, description = payload))
                revisions = Json.decodeFromString<List<Revision>>(payload)
            } else {
                check(result.put(id, entry.toManga()) == null)
            }
        }
        for (revision in revisions.orEmpty()) {
            val edit = result[revision.id]
            require(revision.modifiedAtMillis in 1..253402300799999L)
            check((edit == null) == revision.cleared)
            check(edit == null || (edit.hasEdits && edit.modifiedAtMillis == 0L))
            result[revision.id] = (edit ?: CustomMangaInfo(revision.id, null)).copy(modifiedAtMillis = revision.modifiedAtMillis)
        }
        return result
    }

    // Compare against the document actually loaded. A stale in-memory snapshot must
    // not overwrite a file replaced by a recovery tool or another repository instance.
    private fun requireOriginal(base: File) {
        try {
            check(!File(base.path + ".bak").exists())
            val expected = savedDigest
            if (expected == null) {
                check(!base.exists())
                return
            }
            val digest = MessageDigest.getInstance("SHA-256")
            base.inputStream().use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count == -1) break
                    digest.update(buffer, 0, count)
                }
            }
            check(expected.contentEquals(digest.digest())) { "Custom metadata changed on disk" }
        } catch (e: Exception) {
            storageReadable = false
            throw e
        }
    }

    override fun set(mangaInfo: CustomMangaInfo) {
        synchronized(lock) {
            val current = getRevisionStrict(mangaInfo.id)
            val value = mangaInfo.copy(
                title = mangaInfo.title?.takeUnless { it.isBlank() },
                status = mangaInfo.status?.takeUnless { it == 0L },
                modifiedAtMillis = current?.modifiedAtMillis ?: 0L,
            )
            if (value == current || (current == null && !value.hasEdits)) return
            // A local edit after a clock adjustment must still supersede the last observed event.
            persist(value.copy(modifiedAtMillis = maxOf(System.currentTimeMillis(), value.modifiedAtMillis + 1L)))
        }
    }

    @Serializable
    private data class Revision(val id: Long, val modifiedAtMillis: Long, val cleared: Boolean)

    private companion object {
        // AtomicFile recovery and writes must be serialized even across reopened instances.
        private val lock = Any()
        const val REVISION_TAG = "takimisu.custom-revisions.v1"
    }

    private fun persist(value: CustomMangaInfo) {
        require(value.modifiedAtMillis in 0..253402300799999L)
        reservedId = maxOf(reservedId, value.id)
        val updated = customMangaMap.toMutableMap()
        if (!value.hasEdits && value.modifiedAtMillis == 0L) {
            updated.remove(value.id)
        } else {
            updated[value.id] = value
        }
        // A cleared entry must retain its clock even when no visible edits remain.
        val rows = ArrayList<MangaJson>(updated.size + 1)
        val revisions = mutableListOf<Revision>()
        for (entry in updated.values) {
            if (entry.hasEdits) rows.add(entry.toJson())
            if (entry.modifiedAtMillis > 0L) revisions.add(Revision(entry.id, entry.modifiedAtMillis, !entry.hasEdits))
        }
        if (revisions.isNotEmpty()) rows.add(MangaJson(title = REVISION_TAG, description = Json.encodeToString(revisions)))
        val payload = Json.encodeToString(MangaList(rows))
        val bytes = payload.toByteArray(Charsets.UTF_8)
        val file = checkNotNull(editJson)
        val base = file.baseFile
        // startWrite can recover .bak or truncate a pending .new. Never do either here.
        check(!File(base.path + ".new").exists() && !File(base.path + ".bak").exists())
        val stream = file.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
            requireOriginal(base)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
        // AtomicFile can log a failed rename and return normally. Never publish an unverified edit.
        try {
            file.finishWrite(stream)
            base.inputStream().use { verifyBytes(it, bytes) }
        } catch (e: Exception) {
            storageReadable = false
            throw e
        }
        savedDigest = MessageDigest.getInstance("SHA-256").digest(bytes)
        customMangaMap = updated
    }

    private fun verifyBytes(input: InputStream, bytes: ByteArray) {
        val buffer = ByteArray(8192)
        var offset = 0
        while (offset < bytes.size) {
            val count = input.read(buffer, 0, minOf(buffer.size, bytes.size - offset))
            check(count > 0 && java.util.Arrays.equals(buffer, 0, count, bytes, offset, offset + count)) {
                "Custom metadata write could not be verified"
            }
            offset += count
        }
        check(input.read() == -1) { "Unexpected custom metadata length" }
    }
    // KMK <--

    @Serializable
    data class MangaList(
        val mangas: List<MangaJson>? = null,
    )

    @Serializable
    data class MangaJson(
        var id: Long? = null,
        val title: String? = null,
        val author: String? = null,
        val artist: String? = null,
        val thumbnailUrl: String? = null,
        val description: String? = null,
        val genre: List<String>? = null,
        val status: Long? = null,
    ) {

        fun toManga() = CustomMangaInfo(
            id = this@MangaJson.id!!,
            title = this@MangaJson.title?.takeUnless { it.isBlank() },
            author = this@MangaJson.author,
            artist = this@MangaJson.artist,
            thumbnailUrl = this@MangaJson.thumbnailUrl,
            description = this@MangaJson.description,
            genre = this@MangaJson.genre,
            status = this@MangaJson.status?.takeUnless { it == 0L },
        )
    }

    fun CustomMangaInfo.toJson(): MangaJson {
        return MangaJson(
            id,
            title,
            author,
            artist,
            thumbnailUrl,
            description,
            genre,
            status,
        )
    }
}
