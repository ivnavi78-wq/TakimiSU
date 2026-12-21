package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import tachiyomi.domain.manga.model.CustomMangaInfo

// KMK -->
/** A revision belongs to the complete edit, independently of chapter and favorite versions. */
internal object CustomMetadataPolicy {
    private fun BackupManga.hasEdits() = !customTitle.isNullOrBlank() || customArtist != null || customAuthor != null ||
        customThumbnailUrl != null || customDescription != null || customGenre != null || customEmptyGenre || customStatus != 0

    fun valid(manga: BackupManga): Boolean = with(manga) {
        when {
            customEmptyGenre && !customGenre.isNullOrEmpty() -> false
            customModifiedAt == 0L -> !customCleared
            customModifiedAt !in 1..253402300799999L -> false
            else -> customCleared != hasEdits()
        }
    }

    fun fromBackup(manga: BackupManga, id: Long): CustomMangaInfo? = with(manga) {
        require(valid(manga)) { "Inconsistent custom metadata revision" }
        if (!customCleared && !hasEdits()) return@with null
        CustomMangaInfo(
            id = id,
            title = customTitle?.takeUnless { it.isBlank() },
            author = customAuthor,
            artist = customArtist,
            thumbnailUrl = customThumbnailUrl,
            description = customDescription,
            genre = if (customEmptyGenre) emptyList() else customGenre,
            status = customStatus.takeUnless { it == 0 }?.toLong(),
            modifiedAtMillis = customModifiedAt,
        )
    }

    // A tie between two observed changes must resolve identically on both devices.
    // Prefer keeping the edit to deleting it, then compare the entire payload in a fixed order.
    private fun compare(a: CustomMangaInfo, b: CustomMangaInfo): Int {
        val fields = compareValuesBy(
            a, b, { it.hasEdits }, { it.title }, { it.author }, { it.artist },
            { it.thumbnailUrl }, { it.description }, { it.status }, { it.genre?.size },
        )
        if (fields != 0) return fields
        val genres = a.genre.orEmpty()
        val other = b.genre.orEmpty()
        for (index in genres.indices) {
            val order = genres[index].compareTo(other[index])
            if (order != 0) return order
        }
        return 0
    }

    fun preferred(local: CustomMangaInfo?, incoming: CustomMangaInfo?, manual: Boolean = false): CustomMangaInfo? {
        if (incoming == null) return local
        if (local == null) return incoming
        // Importing an archive is not a request to remove an existing edit.
        if (manual && local.hasEdits && !incoming.hasEdits) return local
        return when {
            local.modifiedAtMillis > incoming.modifiedAtMillis -> local
            local.modifiedAtMillis < incoming.modifiedAtMillis -> incoming
            local.modifiedAtMillis == 0L -> if (manual) incoming else local
            compare(local, incoming) >= 0 -> local
            else -> incoming
        }
    }

    fun copyPreferred(target: BackupManga, local: BackupManga, remote: BackupManga, syncCustom: Boolean) {
        val edit = if (syncCustom) fromBackup(local, 0) else null
        val preferred = if (edit != null && preferred(edit, fromBackup(remote, 0)) === edit) local else remote
        target.customTitle = preferred.customTitle
        target.customArtist = preferred.customArtist
        target.customAuthor = preferred.customAuthor
        target.customThumbnailUrl = preferred.customThumbnailUrl
        target.customDescription = preferred.customDescription
        target.customGenre = preferred.customGenre
        target.customStatus = preferred.customStatus
        target.customModifiedAt = preferred.customModifiedAt
        target.customCleared = preferred.customCleared
        target.customEmptyGenre = preferred.customEmptyGenre
    }
}
// KMK <--
