package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.repository.CustomMangaRepository

class SetCustomMangaInfo(
    private val customMangaRepository: CustomMangaRepository,
) {

    fun set(mangaInfo: CustomMangaInfo) = customMangaRepository.set(mangaInfo)

    // KMK -->
    fun highestReservedId() = customMangaRepository.highestReservedId()

    fun getRevisionStrict(mangaId: Long) = customMangaRepository.getRevisionStrict(mangaId)

    fun restoreRevision(expected: CustomMangaInfo?, replacement: CustomMangaInfo) =
        customMangaRepository.restoreRevision(expected, replacement)
    // KMK <--

    fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo) =
        customMangaRepository.compareAndSet(expected, replacement)
}
