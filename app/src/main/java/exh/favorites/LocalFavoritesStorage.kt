package exh.favorites

import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EXH_SOURCE_ID
import exh.source.isEhBasedManga
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList
import mihon.domain.manga.model.toDomainManga
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.DeleteFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.InsertFavoriteEntries
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class LocalFavoritesStorage(
    private val getFavorites: GetFavorites = Injekt.get(),
    private val getCategories: GetCategories = Injekt.get(),
    private val deleteFavoriteEntries: DeleteFavoriteEntries = Injekt.get(),
    private val getFavoriteEntries: GetFavoriteEntries = Injekt.get(),
    private val insertFavoriteEntries: InsertFavoriteEntries = Injekt.get(),
) {

    suspend fun getChangedDbEntries() = getFavorites.await()
        .asFlow()
        .loadDbCategories()
        .parseToFavoriteEntries()
        .getChangedEntries()

    suspend fun getChangedRemoteEntries(entries: List<EHentai.ParsedManga>) = entries
        .asFlow()
        .map {
            it.fav to it.manga.toDomainManga(EXH_SOURCE_ID).copy(
                favorite = true,
                dateAdded = System.currentTimeMillis(),
            )
        }
        .parseToFavoriteEntries()
        .getChangedEntries()

    suspend fun snapshotEntries() {
        val dbMangas = getFavorites.await()
            .asFlow()
            .loadDbCategories()
            .parseToFavoriteEntries()

        // KMK -->
        insertFavoriteEntries.replaceSnapshot(dbMangas.toList())
        // KMK <--
    }

    suspend fun clearSnapshots() {
        deleteFavoriteEntries.await()
    }

    private suspend fun Flow<FavoriteEntry>.getChangedEntries(): ChangeSet {
        val terminated = toList()

        val databaseEntries = getFavoriteEntries.await()

        return ChangeSet(
            added = unmatched(terminated, databaseEntries),
            removed = unmatched(databaseEntries, terminated),
        )
    }

    // KMK -->
    private data class GalleryKey(val gid: String, val token: String, val category: Int)

    private fun unmatched(entries: List<FavoriteEntry>, other: List<FavoriteEntry>): List<FavoriteEntry> {
        val keys = buildSet {
            for (entry in other) {
                add(GalleryKey(entry.gid, entry.token, entry.category))
                entry.alternativeKey()?.let(::add)
            }
        }
        return entries.groupBy { it.gid to it.token }.values.mapNotNull { group ->
            group.first().takeIf {
                group.none { entry -> GalleryKey(entry.gid, entry.token, entry.category) in keys || entry.alternativeKey() in keys }
            }
        }
    }

    private fun FavoriteEntry.alternativeKey(): GalleryKey? {
        val gid = otherGid ?: return null
        val token = otherToken ?: return null
        return GalleryKey(gid, token, category)
    }
    // KMK <--

    private suspend fun Flow<Manga>.loadDbCategories(): Flow<Pair<Int, Manga>> {
        val categoryPositions = getCategories.await()
            .filterNot(Category::isSystemCategory)
            .mapIndexed { index, category -> category.id to index }.toMap()

        return filter(::validateDbManga).mapNotNull {
            val category = getCategories.await(it.id).firstOrNull() ?: return@mapNotNull null
            val position = categoryPositions[category.id] ?: return@mapNotNull null
            position to it
        }
    }

    private fun Flow<Pair<Int, Manga>>.parseToFavoriteEntries() =
        filter { (_, manga) ->
            validateDbManga(manga)
        }.mapNotNull { (categoryId, manga) ->
            FavoriteEntry(
                title = manga.ogTitle,
                gid = EHentaiSearchMetadata.galleryId(manga.url),
                token = EHentaiSearchMetadata.galleryToken(manga.url),
                category = categoryId,
            ).also {
                if (it.category !in 0..MAX_CATEGORIES) {
                    return@mapNotNull null
                }
            }
        }

    private fun validateDbManga(manga: Manga) =
        manga.favorite && manga.isEhBasedManga()

    companion object {
        const val MAX_CATEGORIES = 9
    }
}

data class ChangeSet(
    val added: List<FavoriteEntry>,
    val removed: List<FavoriteEntry>,
)
