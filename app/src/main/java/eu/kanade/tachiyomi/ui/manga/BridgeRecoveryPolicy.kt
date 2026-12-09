package eu.kanade.tachiyomi.ui.manga

import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga

/** Plan recovery from the currently persisted graph, not from a stale journal alone. */
internal object BridgeRecoveryPolicy {
    fun hasVerifiedDonorReads(snapshot: ChapterBridgeLink, donor: Manga, chapters: List<Chapter>): Boolean {
        if (donor.id != snapshot.bridgeMangaId || donor.source != snapshot.bridgeSourceId ||
            donor.url != snapshot.bridgeUrl || snapshot.pendingPortableReads.isNotEmpty() || chapters.isEmpty()
        ) {
            return false
        }
        val byId = chapters.associateBy { it.id }
        if (snapshot.readChapterNumbers.any { number -> snapshot.readRecords.none { it.chapterNumber == number } }) return false
        if (snapshot.maxReadBridgedChapter >= 0.0 &&
            snapshot.readRecords.none { it.chapterNumber >= snapshot.maxReadBridgedChapter }
        ) {
            return false
        }
        return snapshot.readRecords.all { record ->
            val chapter = byId[record.chapterId]
            record.donorMangaId == donor.id && record.donorSourceId == donor.source &&
                record.donorUrl == donor.url && chapter != null && chapter.mangaId == donor.id &&
                chapter.read && chapter.url == record.chapterUrl && chapter.name == record.chapterName &&
                chapter.chapterNumber == record.chapterNumber
        }
    }

    fun restore(
        links: Map<Long, ChapterBridgeLink>,
        snapshot: ChapterBridgeLink,
        destinationId: Long,
        allowVerifiedRetirement: Boolean = false,
    ): Map<Long, ChapterBridgeLink>? {
        val originalId = snapshot.primaryMangaId
        if (originalId <= 0L || destinationId <= 0L || originalId == destinationId ||
            snapshot.bridgeMangaId <= 0L || originalId == snapshot.bridgeMangaId || snapshot.bridgeUrl.isBlank()
        ) {
            return null
        }
        val original = links[originalId]
        val destination = links[destinationId]
        fun sameDonor(link: ChapterBridgeLink) =
            link.bridgeMangaId == snapshot.bridgeMangaId &&
                link.bridgeSourceId == snapshot.bridgeSourceId && link.bridgeUrl == snapshot.bridgeUrl

        if (original != null && !sameDonor(original)) return null
        if (links.values.any {
                it.bridgeMangaId == snapshot.bridgeMangaId &&
                    it.primaryMangaId != originalId && it.primaryMangaId != destinationId
            }
        ) {
            return null
        }
        val moved = destination?.takeIf(::sameDonor)
        if (original != null) {
            // Already recovered or never moved. Do not reintroduce resolved portable records.
            return links.takeIf { moved == null }
        }
        if (moved != null) {
            // Current persisted link is authoritative, including newer reads and resolved records.
            if (originalId in links.values.map { it.bridgeMangaId }) return null
            return links - destinationId + (originalId to moved.copy(primaryMangaId = originalId))
        }
        // Absence is ambiguous (manual removal, completed bridge, or failed move).
        // Only an independently verified donor retirement can reconstruct a missing link.
        if (!allowVerifiedRetirement || destinationId != snapshot.bridgeMangaId ||
            destination != null || originalId in links.values.map { it.bridgeMangaId }
        ) {
            return null
        }
        return links + (originalId to snapshot)
    }
}
