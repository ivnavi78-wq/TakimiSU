package tachiyomi.data.manga

import android.content.Context
import android.util.AtomicFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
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

class CustomMangaRepositoryImpl(
    private val context: Context,
    private val enabled: Boolean = true,
    // KMK -->
    private val secondaryProfile: () -> Boolean = { false },
    readOwner: (() -> String)? = null,
    readReceipt: (() -> String)? = null,
    // KMK <--
) : CustomMangaRepository {
    // KMK --> Production initialization runs on IO, even if DI first asks from the main thread.
    private var editJson: AtomicFile? = null
    private var savedDigest: ByteArray? = null
    private var pending: EditRestoreJournal.Entry? = null
    private lateinit var journal: EditRestoreJournal
    private var databaseId: String? = null
    private var bound = false

    @Volatile
    private var storageReadable = false

    @Volatile
    private var ready = false

    private var customMangaMap: Map<Long, CustomMangaInfo> = emptyMap()

    @Volatile
    private var published: Map<Long, CustomMangaInfo> = emptyMap()

    @Volatile
    private var reservedId = 0L
    private var allocationFloor = 0L

    private val startup = if (readReceipt != null || readOwner != null) {
        CoroutineScope(Dispatchers.IO).async { initialize(readOwner, readReceipt) }
    } else {
        initialize(null, null)
        null
    }

    override suspend fun awaitReady() {
        startup?.await()
    }

    private fun initialize(readOwner: (() -> String)?, readReceipt: (() -> String)?) {
        if (!enabled) return
        try {
            val root = checkNotNull(context.getExternalFilesDir(null))
            val directory = if (secondaryProfile()) {
                File(root, "alternate-library").also { check(it.mkdirs() || it.isDirectory) }
            } else {
                root
            }
            val base = File(directory, "edits.json")
            editJson = AtomicFile(base)
            journal = EditRestoreJournal(base)
            databaseId = readOwner?.invoke()?.also { require(it.matches(Regex("[a-f0-9]{32}"))) }
            val entry = synchronized(lock) {
                check(base !in active)
                bound = journal.hasOwner(databaseId)
                journal.read()
            }
            // Never wait for SQLite while holding the document lock.
            val receipt = entry?.let { checkNotNull(readReceipt).invoke() }
            synchronized(lock) {
                check(base !in active && journal.hasOwner(databaseId) == bound && journal.read() == entry)
                if (entry != null) {
                    check(receipt == entry.before || receipt == entry.after)
                    journal.protectInterruptedFirstWrite(entry, checkNotNull(receipt))
                }
                storageReadable = true
                customMangaMap = fetchCustomData()
                check(storageReadable)
                // Only adopt a successfully decoded legacy file. A pending import must also have
                // proved its receipt above. Leave an empty installation untouched until first write.
                if (savedDigest != null) bindOwner()
                customMangaMap.keys.forEach(::reserve)
                if (entry != null) {
                    pending = entry
                    settle(entry, committed = receipt == entry.after)
                }
                published = customMangaMap
                ready = true
            }
        } catch (_: Exception) {
            storageReadable = false
        }
    }

    private fun bindOwner() {
        try {
            check(journal.hasOwner(databaseId) == bound)
            if (bound) return
            val owner = databaseId ?: return
            requireOriginal(checkNotNull(editJson).baseFile)
            journal.bind(owner)
            bound = true
        } catch (failure: Exception) {
            storageReadable = false
            throw failure
        }
    }

    override fun highestReservedId(): Long? = if (ready && storageReadable) reservedId else null

    private fun reserve(id: Long) {
        reservedId = maxOf(reservedId, id)
        if (id <= MAX_REGULAR_ID) allocationFloor = maxOf(allocationFloor, id)
    }

    override fun nextMangaId(highestId: Long, legacySequence: () -> Long): Long? {
        val upper = highestReservedId() ?: return null
        // Never call the driver while holding the file lock. Only an extreme legacy reservation
        // needs this extra query. Keep existing databases and all ordinary IDs on the same path.
        val history = if (upper > MAX_REGULAR_ID) legacySequence() else 0L
        return synchronized(lock) {
            if (!ready || !storageReadable) return@synchronized null
            if (upper <= MAX_REGULAR_ID && reservedId > MAX_REGULAR_ID) return@synchronized null
            var candidate = maxOf(highestId, history, allocationFloor)
            while (candidate < Long.MAX_VALUE - 1L) {
                candidate++
                // Both visible edits and retained clear events own their numeric identity.
                if (candidate !in customMangaMap) return@synchronized candidate
            }
            null
        }
    }

    override fun get(mangaId: Long) = if (ready && storageReadable) published[mangaId]?.takeIf { it.hasEdits } else null

    private fun snapshot(info: CustomMangaInfo) = EditRestoreJournal.Snapshot(info.toJson(), info.modifiedAtMillis)

    override fun beginRestore(
        expected: CustomMangaInfo?,
        selected: CustomMangaInfo,
        before: String,
        after: String,
    ): Boolean = synchronized(lock) {
        if (getRevisionStrict(selected.id) != expected) return@synchronized false
        val base = checkNotNull(editJson).baseFile
        check(base !in active && pending == null)
        requireOriginal(base)
        bindOwner()
        val entry = EditRestoreJournal.Entry(
            before,
            after,
            savedDigest == null,
            expected?.let(::snapshot),
            snapshot(selected),
            1,
        )
        journal.prepare(entry)
        active.add(base)
        pending = entry
        persist(selected)
        true
    }

    override fun finishRestore(after: String, committed: Boolean) {
        synchronized(lock) {
            val entry = pending?.takeIf { it.after == after } ?: return
            try {
                check(storageReadable)
                settle(entry, committed)
            } catch (failure: Exception) {
                storageReadable = false
                // Preserve the original SQL rollback exception. The next startup retries the journal.
                if (committed) throw failure
            } finally {
                active.remove(checkNotNull(editJson).baseFile)
            }
        }
    }

    private fun settle(entry: EditRestoreJournal.Entry, committed: Boolean) {
        check(journal.read() == entry)
        val selected = entry.selected.value()
        val previous = entry.previous?.value()
        val actual = customMangaMap[selected.id]
        requireOriginal(checkNotNull(editJson).baseFile)
        when {
            actual == selected && !committed -> persist(previous ?: CustomMangaInfo(selected.id, null))
            actual == selected -> Unit
            actual == previous && !committed -> Unit // No publication or an already completed rollback.
            else -> check(actual != null && actual.modifiedAtMillis > maxOf(selected.modifiedAtMillis, previous?.modifiedAtMillis ?: 0L))
        }
        journal.finish(entry)
        pending = null
        published = customMangaMap
    }
    // KMK <--

    override fun getStrict(mangaId: Long) = getRevisionStrict(mangaId)?.takeIf { it.hasEdits }

    override fun getRevisionStrict(mangaId: Long): CustomMangaInfo? = synchronized(lock) {
        check(ready && storageReadable) { "Custom manga metadata could not be read" }
        check(pending?.selected?.fields?.id != mangaId) { "Unresolved custom metadata transaction" }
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
            check(ready && storageReadable) { "Custom manga metadata could not be read" }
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
            check(journal.hasOwner(databaseId) == bound)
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
            check(ready && storageReadable)
            val current = customMangaMap[mangaInfo.id]
            val value = mangaInfo.copy(
                title = mangaInfo.title?.takeUnless { it.isBlank() },
                status = mangaInfo.status?.takeUnless { it == 0L },
                modifiedAtMillis = current?.modifiedAtMillis ?: 0L,
            )
            // A manual edit matching the speculative value still needs its own clock.
            val speculative = pending?.selected?.value()
            if ((speculative == null || speculative.id != value.id || current != speculative) &&
                (value == current || (current == null && !value.hasEdits))
            ) {
                return
            }
            // A local edit after a clock adjustment must still supersede the last observed event.
            persist(value.copy(modifiedAtMillis = maxOf(System.currentTimeMillis(), value.modifiedAtMillis + 1L)))
        }
    }

    @Serializable
    private data class Revision(val id: Long, val modifiedAtMillis: Long, val cleared: Boolean)

    private companion object {
        // AtomicFile recovery and writes must be serialized even across reopened instances.
        private val lock = Any()
        private val active = mutableSetOf<File>()
        // Never jump into the last Int.MAX_VALUE rowids solely because of a legacy file.
        // A network batch can contain up to Int.MAX_VALUE items.
        const val MAX_REGULAR_ID = Long.MAX_VALUE - Int.MAX_VALUE
        const val REVISION_TAG = "takimisu.custom-revisions.v1"
    }

    private fun persist(value: CustomMangaInfo) {
        require(value.modifiedAtMillis in 0..253402300799999L)
        reserve(value.id)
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
        check(journal.read() == pending)
        bindOwner()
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
        // The file is durable before SQL commits. Hide the speculative value even if the
        // driver loses the callback. Later local writes publish only their own owner.
        val withheld = pending?.selected?.value()
        if (withheld == null || updated[withheld.id] != withheld) {
            published = updated
        } else if (value.id != withheld.id) {
            published = published.toMutableMap().apply {
                if (updated.containsKey(value.id)) put(value.id, value) else remove(value.id)
            }
        }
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
