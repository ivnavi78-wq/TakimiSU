package tachiyomi.domain.manga.repository

import tachiyomi.domain.manga.model.CustomMangaInfo

interface CustomMangaRepository {

    fun get(mangaId: Long): CustomMangaInfo?

    fun getStrict(mangaId: Long): CustomMangaInfo?

    /** Compare against the expected edit and persist under the same repository lock. */
    fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean

    fun set(mangaInfo: CustomMangaInfo)
}
