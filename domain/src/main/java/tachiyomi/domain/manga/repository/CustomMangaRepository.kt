package tachiyomi.domain.manga.repository

import tachiyomi.domain.manga.model.CustomMangaInfo

interface CustomMangaRepository {

    fun get(mangaId: Long): CustomMangaInfo?

    fun getStrict(mangaId: Long): CustomMangaInfo?

    // KMK --> The reader sees no override after a clear, while sync must still retain the event.
    suspend fun awaitReady() = Unit

    fun beginRestore(expected: CustomMangaInfo?, selected: CustomMangaInfo, before: String, after: String): Boolean =
        error("Durable custom restore unavailable")

    fun finishRestore(after: String, committed: Boolean): Unit = error("Durable custom restore unavailable")

    /** Null means the edit file cannot establish a safe upper bound for a new owner. */
    fun highestReservedId(): Long? = 0L

    /** Called by the writer transaction. A null result forbids assigning a fresh identity. */
    fun nextMangaId(highestId: Long, legacySequence: () -> Long): Long? {
        val floor = maxOf(highestId, highestReservedId() ?: return null)
        return if (floor < Long.MAX_VALUE - 1L) floor + 1L else null
    }

    fun getRevisionStrict(mangaId: Long): CustomMangaInfo? = getStrict(mangaId)

    /** Restore a snapshot only if no other local writer has superseded it. */
    fun restoreRevision(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean =
        compareAndSet(expected, replacement)
    // KMK <--

    /** Compare against the expected edit and persist under the same repository lock. */
    fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean

    fun set(mangaInfo: CustomMangaInfo)
}
