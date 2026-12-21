package tachiyomi.data.manga

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository
import java.io.File
import java.io.FileNotFoundException

class CustomMangaRepositoryImpl(context: Context) : CustomMangaRepository {
    private val editJson = AtomicFile(File(context.getExternalFilesDir(null), "edits.json"))
    private val lock = Any()
    private var storageReadable = true
    private var customMangaMap = fetchCustomData()

    // KMK -->
    // SQLite may reuse a deleted INTEGER PRIMARY KEY. Keep even cleared revisions reserved.
    @Volatile
    private var reservedId = customMangaMap.keys.maxOrNull()?.coerceAtLeast(0L) ?: 0L

    override fun highestReservedId(): Long = reservedId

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

    private fun fetchCustomData(): Map<Long, CustomMangaInfo> {
        // Let AtomicFile recover a legacy backup before deciding the file is absent.
        return try {
            val json = editJson.openRead().bufferedReader().use {
                Json.decodeFromString<MangaList>(it.readText())
            }
            // KMK --> Preserve the exact old edits.json schema. Older readers skip rows without an id.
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
            result
            // KMK <--
        } catch (_: FileNotFoundException) {
            val base = editJson.baseFile
            val parent = base.parentFile
            val hasExistingData = base.exists() ||
                File(base.path + ".bak").exists() ||
                File(base.path + ".new").exists()
            // Only an absent file in an accessible directory is a clean first run.
            storageReadable = !hasExistingData && parent?.isDirectory == true && parent.canRead()
            emptyMap()
        } catch (_: Exception) {
            // Do not overwrite a file we failed to read with an empty replacement.
            storageReadable = false
            emptyMap()
        }
    }

    // KMK -->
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
        val stream = editJson.startWrite()
        try {
            stream.write(bytes)
            stream.fd.sync()
        } catch (e: Exception) {
            editJson.failWrite(stream)
            throw e
        }
        // AtomicFile can log a failed rename and return normally. Never publish an unverified edit.
        storageReadable = false
        editJson.finishWrite(stream)
        editJson.openRead().buffered().use { input ->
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
        storageReadable = true
        customMangaMap = updated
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
