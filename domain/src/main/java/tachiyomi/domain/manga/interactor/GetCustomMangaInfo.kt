package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.repository.CustomMangaRepository

class GetCustomMangaInfo(
    private val customMangaRepository: CustomMangaRepository,
) {

    fun get(mangaId: Long) = customMangaRepository.get(mangaId)

    // KMK -->
    fun getRevisionStrict(mangaId: Long) = customMangaRepository.getRevisionStrict(mangaId)
    // KMK <--

    fun getStrict(mangaId: Long) = customMangaRepository.getStrict(mangaId)
}
