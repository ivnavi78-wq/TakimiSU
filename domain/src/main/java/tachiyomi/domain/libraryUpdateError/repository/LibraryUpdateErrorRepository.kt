package tachiyomi.domain.libraryUpdateError.repository

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError

interface LibraryUpdateErrorRepository {

    // KMK -->
    suspend fun isCurrent(error: LibraryUpdateError): Boolean

    suspend fun deleteUnchanged(errors: List<LibraryUpdateError>): List<Long>
    // KMK <--

    suspend fun getAll(): List<LibraryUpdateError>

    fun getAllAsFlow(): Flow<List<LibraryUpdateError>>

    // KMK -->
    suspend fun getSelectedErrors(mangaIds: Set<Long>): List<LibraryUpdateError>

    suspend fun deleteAfterRefresh(reviewed: LibraryUpdateError)

    suspend fun getFavoriteErrorMessage(mangaId: Long): String?
    // KMK <--

    suspend fun deleteAll()

    suspend fun delete(errorIds: List<Long>)

    suspend fun deleteMangaError(mangaIds: List<Long>)

    suspend fun cleanUnrelevantMangaErrors()

    suspend fun upsert(libraryUpdateError: LibraryUpdateError)

    suspend fun insert(libraryUpdateError: LibraryUpdateError)

    suspend fun insertAll(libraryUpdateErrors: List<LibraryUpdateError>)
}
