
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.all.EHentai
import exh.favorites.LocalFavoritesStorage
import exh.metadata.metadata.EHentaiSearchMetadata
import exh.source.EXH_SOURCE_ID
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.manga.interactor.GetCustomMangaInfo
import tachiyomi.domain.manga.interactor.GetFavoriteEntries
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.FavoriteEntry
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.repository.CustomMangaRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.InjektScope
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.registry.default.DefaultRegistrar

class Tester {

    @Test
    fun localFavoritesStorageTester(): Unit = runBlocking {
        val favorites = listOf(
            Manga.create().copy(
                id = 1,
                favorite = true,
                source = EXH_SOURCE_ID,
                url = "/g/gid/token",
            ),
            // an alias for gid2/token2
            Manga.create().copy(
                id = 3,
                favorite = true,
                source = EXH_SOURCE_ID,
                url = "/g/gid3/token3",
            ),
            // add this one to library
            Manga.create().copy(
                id = 3,
                favorite = true,
                source = EXH_SOURCE_ID,
                url = "/g/gid4/token4",
            ),
        )
        val categories = listOf(
            Category(
                id = 1,
                name = "a",
                order = 1,
                flags = 0,
                // KMK -->
                hidden = false,
                // KMK <--
            ),
        )
        val favoriteEntries = listOf(
            FavoriteEntry(
                gid = "gid",
                token = "token",
                title = "a",
                category = 0,
            ),
            FavoriteEntry(
                gid = "gid2",
                token = "token2",
                title = "a",
                category = 0,
            ),
            // the alias for gid2/token2
            FavoriteEntry(
                gid = "gid2",
                token = "token2",
                title = "a",
                category = 0,
                otherGid = "gid3",
                otherToken = "token3",
            ),
            // removed on remote and local
            FavoriteEntry(
                gid = "gid6",
                token = "token6",
                title = "a",
                category = 0,
            ),
        )

        val getFavorites = mockk<GetFavorites>()
        coEvery { getFavorites.await() } returns favorites

        val getCategories = mockk<GetCategories>()
        coEvery { getCategories.await() } returns categories
        coEvery { getCategories.await(any()) } returns categories

        val getFavoriteEntries = mockk<GetFavoriteEntries>()
        coEvery { getFavoriteEntries.await() } returns favoriteEntries

        val storage = LocalFavoritesStorage(
            getFavorites = getFavorites,
            getCategories = getCategories,
            deleteFavoriteEntries = mockk(),
            getFavoriteEntries = getFavoriteEntries,
            insertFavoriteEntries = mockk(),
        )

        val (added, removed) = storage.getChangedDbEntries()
        assertEquals(listOf("gid4" to "token4"), added.map { it.gid to it.token })
        assertEquals(listOf("gid6" to "token6"), removed.map { it.gid to it.token })

        val (remoteAdded, remoteRemoved) = storage.getChangedRemoteEntries(
            listOf(
                EHentai.ParsedManga(
                    0,
                    SManga("/g/gid/token", "a"),
                    EHentaiSearchMetadata(),
                ),
                EHentai.ParsedManga(
                    0,
                    SManga("/g/gid2/token2", "a"),
                    EHentaiSearchMetadata(),
                ),
                // added on remote
                EHentai.ParsedManga(
                    0,
                    SManga("/g/gid5/token5", "a"),
                    EHentaiSearchMetadata(),
                ),
            ),
        )

        assertEquals(listOf("gid5" to "token5"), remoteAdded.map { it.gid to it.token })
        assertEquals(listOf("gid6" to "token6"), remoteRemoved.map { it.gid to it.token })
    }

    companion object {
        private lateinit var previousInjekt: InjektScope

        @JvmStatic
        @BeforeAll
        fun before() {
            previousInjekt = Injekt
            Injekt = InjektScope(DefaultRegistrar())
            Injekt.addSingletonFactory {
                GetCustomMangaInfo(
                    object : CustomMangaRepository {
                        private val edits = mutableMapOf<Long, CustomMangaInfo>()

                        override fun get(mangaId: Long): CustomMangaInfo? =
                            synchronized(edits) { edits[mangaId] }

                        override fun getStrict(mangaId: Long): CustomMangaInfo? = get(mangaId)

                        override fun compareAndSet(expected: CustomMangaInfo?, replacement: CustomMangaInfo): Boolean =
                            synchronized(edits) {
                                if (edits[replacement.id] != expected) return@synchronized false
                                set(replacement)
                                true
                            }

                        override fun set(mangaInfo: CustomMangaInfo) {
                            synchronized(edits) {
                                with(mangaInfo) {
                                    if (title == null && author == null && artist == null && thumbnailUrl == null &&
                                        description == null && genre == null && status == null
                                    ) {
                                        edits.remove(id)
                                    } else {
                                        edits[id] = mangaInfo
                                    }
                                }
                            }
                        }
                    },
                )
            }
        }

        @JvmStatic
        @AfterAll
        fun after() {
            Injekt = previousInjekt
        }
    }
}
