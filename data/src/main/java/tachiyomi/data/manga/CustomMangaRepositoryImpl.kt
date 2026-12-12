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

    override fun get(mangaId: Long) = synchronized(lock) { customMangaMap[mangaId] }

    override fun getStrict(mangaId: Long): CustomMangaInfo? = synchronized(lock) {
        check(storageReadable) { "Custom manga metadata could not be read" }
        customMangaMap[mangaId]
    }

    override fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean =
        synchronized(lock) {
            check(storageReadable) { "Custom manga metadata could not be read" }
            if (customMangaMap[replacement.id] != expected) return@synchronized false
            set(replacement)
            true
        }

    private fun fetchCustomData(): Map<Long, CustomMangaInfo> {
        // Let AtomicFile recover a legacy backup before deciding the file is absent.
        return try {
            val json = editJson.openRead().bufferedReader().use {
                Json.decodeFromString<MangaList>(it.readText())
            }
            json.mangas.orEmpty().mapNotNull { mangaJson ->
                val id = mangaJson.id ?: return@mapNotNull null
                id to mangaJson.toManga()
            }.toMap()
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

    override fun set(mangaInfo: CustomMangaInfo) {
        synchronized(lock) {
            check(storageReadable) { "Custom manga metadata could not be read" }
            val updated = customMangaMap.toMutableMap()
            if (
                mangaInfo.title == null &&
                mangaInfo.author == null &&
                mangaInfo.artist == null &&
                mangaInfo.thumbnailUrl == null &&
                mangaInfo.description == null &&
                mangaInfo.genre == null &&
                mangaInfo.status == null
            ) {
                updated.remove(mangaInfo.id)
            } else {
                updated[mangaInfo.id] = mangaInfo
            }
            if (updated == customMangaMap) return
            // Persist even an empty map; deleting the last edit must survive restart.
            val payload = Json.encodeToString(MangaList(updated.values.map { it.toJson() }))
            // KMK -->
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
            // KMK <--
            customMangaMap = updated
        }
    }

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
