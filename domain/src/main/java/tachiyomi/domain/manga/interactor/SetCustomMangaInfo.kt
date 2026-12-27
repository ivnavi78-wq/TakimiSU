package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository

class SetCustomMangaInfo(
    private val customMangaRepository: CustomMangaRepository,
) {

    fun set(mangaInfo: CustomMangaInfo) = customMangaRepository.set(mangaInfo)

    // KMK -->
    suspend fun awaitReady() = customMangaRepository.awaitReady()

    fun beginRestore(expected: CustomMangaInfo?, selected: CustomMangaInfo, before: String, after: String) =
        customMangaRepository.beginRestore(expected, selected, before, after)

    fun finishRestore(after: String, committed: Boolean) = customMangaRepository.finishRestore(after, committed)

    fun highestReservedId() = customMangaRepository.highestReservedId()

    fun nextMangaId(highestId: Long, legacySequence: () -> Long) =
        customMangaRepository.nextMangaId(highestId, legacySequence)

    fun getRevisionStrict(mangaId: Long) = customMangaRepository.getRevisionStrict(mangaId)

    fun restoreRevision(expected: CustomMangaInfo?, replacement: CustomMangaInfo) =
        customMangaRepository.restoreRevision(expected, replacement)
    // KMK <--

    fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo) =
        customMangaRepository.compareAndSet(expected, replacement)
}
