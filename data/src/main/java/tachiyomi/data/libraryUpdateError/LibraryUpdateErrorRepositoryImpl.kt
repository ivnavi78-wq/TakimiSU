package tachiyomi.data.libraryUpdateError

import kotlinx.coroutines.flow.Flow
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.libraryUpdateError.model.LibraryUpdateError
import tachiyomi.domain.libraryUpdateError.repository.LibraryUpdateErrorRepository

class LibraryUpdateErrorRepositoryImpl(
    private val handler: DatabaseHandler,
) : LibraryUpdateErrorRepository {

    // KMK --> An upsert can change the message without changing the row ID.
    override suspend fun isCurrent(error: LibraryUpdateError): Boolean =
        handler.awaitOneOrNull { libraryUpdateErrorQueries.getErrorById(error.id, libraryUpdateErrorMapper) } == error

    override suspend fun deleteUnchanged(errors: List<LibraryUpdateError>): List<Long> {
        if (errors.isEmpty()) return emptyList()
        return handler.await(inTransaction = true) {
            val current = errors.distinctBy { it.id }.filter { expected ->
                libraryUpdateErrorQueries.getErrorById(expected.id, libraryUpdateErrorMapper).executeAsOneOrNull() == expected
            }
            current.map { it.id }.chunked(500).forEach { libraryUpdateErrorQueries.deleteErrors(_ids = it) }
            current.map { it.mangaId }
        }
    }
    // KMK <--

    override suspend fun getAll(): List<LibraryUpdateError> {
        return handler.awaitList {
            libraryUpdateErrorQueries.getAllErrors(libraryUpdateErrorMapper)
        }
    }

    override fun getAllAsFlow(): Flow<List<LibraryUpdateError>> {
        return handler.subscribeToList {
            libraryUpdateErrorQueries.getAllErrors(libraryUpdateErrorMapper)
        }
    }

    // KMK -->
    override suspend fun getSelectedErrors(mangaIds: Set<Long>): List<LibraryUpdateError> {
        if (mangaIds.isEmpty()) return emptyList()
        return handler.await(inTransaction = mangaIds.size > 500) {
            mangaIds.chunked(500).flatMap {
                libraryUpdateErrorQueries.getSelectedErrors(it, libraryUpdateErrorMapper).executeAsList()
            }
        }
    }

    override suspend fun deleteAfterRefresh(reviewed: LibraryUpdateError) {
        handler.await {
            libraryUpdateErrorQueries.deleteAfterRefresh(
                id = reviewed.id,
                mangaId = reviewed.mangaId,
                messageId = reviewed.messageId,
                lastUpdate = reviewed.lastUpdate,
            )
        }
    }

    override suspend fun getFavoriteErrorMessage(mangaId: Long): String? = handler.awaitOneOrNull {
        libraryUpdateErrorQueries.getFavoriteErrorMessage(mangaId)
    }
    // KMK <--

    override suspend fun deleteAll() {
        return handler.await { libraryUpdateErrorQueries.deleteAllErrors() }
    }

    override suspend fun delete(errorIds: List<Long>) {
        if (errorIds.isEmpty()) return
        return handler.await(inTransaction = true) {
            errorIds.distinct().chunked(500).forEach { libraryUpdateErrorQueries.deleteErrors(_ids = it) }
        }
    }

    override suspend fun deleteMangaError(mangaIds: List<Long>) {
        // KMK -->
        if (mangaIds.isEmpty()) return
        return handler.await(inTransaction = true) {
            // SQLDelight invalidates observers even when DELETE affects no rows.
            // Read and clear together so successful refreshes still remove actual errors.
            mangaIds.distinct().chunked(500).forEach { ids ->
                if (libraryUpdateErrorQueries.getFirstMangaErrorId(ids).executeAsOneOrNull() != null) {
                    libraryUpdateErrorQueries.deleteMangaErrors(mangaIds = ids)
                }
            }
        }
        // KMK <--
    }

    override suspend fun cleanUnrelevantMangaErrors() {
        return handler.await {
            libraryUpdateErrorQueries.cleanUnrelevantMangaErrors()
        }
    }

    override suspend fun upsert(libraryUpdateError: LibraryUpdateError) {
        return handler.await(inTransaction = true) {
            libraryUpdateErrorQueries.upsert(
                mangaId = libraryUpdateError.mangaId,
                messageId = libraryUpdateError.messageId,
            )
        }
    }

    override suspend fun insert(libraryUpdateError: LibraryUpdateError) {
        return handler.await(inTransaction = true) {
            libraryUpdateErrorQueries.insert(
                mangaId = libraryUpdateError.mangaId,
                messageId = libraryUpdateError.messageId,
            )
        }
    }

    override suspend fun insertAll(libraryUpdateErrors: List<LibraryUpdateError>) {
        return handler.await(inTransaction = true) {
            libraryUpdateErrors.forEach {
                libraryUpdateErrorQueries.insert(
                    mangaId = it.mangaId,
                    messageId = it.messageId,
                )
            }
        }
    }
}
