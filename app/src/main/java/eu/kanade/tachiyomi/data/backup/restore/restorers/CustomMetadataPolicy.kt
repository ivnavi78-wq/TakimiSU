package eu.kanade.tachiyomi.data.backup.restore.restorers

import eu.kanade.tachiyomi.data.backup.models.BackupManga
import tachiyomi.domain.manga.model.CustomMangaInfo

/** Custom edits have no independent clock. Prefer an existing local edit over a remote replacement. */
internal object CustomMetadataPolicy {
    fun fromBackup(manga: BackupManga, id: Long): CustomMangaInfo? = with(manga) {
        if (customTitle == null && customArtist == null && customAuthor == null &&
            customThumbnailUrl == null && customDescription == null && customGenre == null && customStatus == 0
        ) {
            return@with null
        }
        CustomMangaInfo(
            id = id,
            title = customTitle,
            author = customAuthor,
            artist = customArtist,
            thumbnailUrl = customThumbnailUrl,
            description = customDescription,
            genre = customGenre,
            status = customStatus.takeUnless { it == 0 }?.toLong(),
        )
    }

    fun copyPreferred(target: BackupManga, local: BackupManga, remote: BackupManga, syncCustom: Boolean) {
        val preferred = if (syncCustom && fromBackup(local, 0) != null) local else remote
        target.customTitle = preferred.customTitle
        target.customArtist = preferred.customArtist
        target.customAuthor = preferred.customAuthor
        target.customThumbnailUrl = preferred.customThumbnailUrl
        target.customDescription = preferred.customDescription
        target.customGenre = preferred.customGenre
        target.customStatus = preferred.customStatus
    }
}
