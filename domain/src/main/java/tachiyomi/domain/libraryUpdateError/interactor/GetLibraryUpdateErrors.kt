package tachiyomi.domain.libraryUpdateError.interactor

import kotlinx.coroutines.flow.Flow
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateError.repository.LibraryUpdateErrorRepository

class GetLibraryUpdateErrors(
    private val libraryUpdateErrorRepository: LibraryUpdateErrorRepository,
) {

    // KMK -->
    suspend fun isCurrent(error: LibraryUpdateError): Boolean = libraryUpdateErrorRepository.isCurrent(error)
    // KMK <--

    fun subscribe(): Flow<List<LibraryUpdateError>> {
        return libraryUpdateErrorRepository.getAllAsFlow()
    }

    // KMK -->
    suspend fun snapshot(mangaIds: Set<Long>?): Map<Long, LibraryUpdateError> {
        val rows = if (mangaIds == null) await() else libraryUpdateErrorRepository.getSelectedErrors(mangaIds)
        return rows.associateBy { it.mangaId }
    }

    suspend fun favoriteMessage(mangaId: Long): String? = libraryUpdateErrorRepository.getFavoriteErrorMessage(mangaId)
    // KMK <--

    suspend fun await(): List<LibraryUpdateError> {
        return libraryUpdateErrorRepository.getAll()
    }
}
