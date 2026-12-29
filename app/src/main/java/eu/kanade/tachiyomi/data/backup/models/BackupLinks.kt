package eu.kanade.tachiyomi.data.backup.models

import kotlinx.serialization.Serializable
import kotlinx.serialization.protobuf.ProtoNumber

// KMK -->
/** Only explicit edits produce a revision. An absent field cannot request a removal. */
@Serializable
data class BackupCategoryLink(
    @ProtoNumber(1) val order: Long,
    @ProtoNumber(2) val revision: Long,
    @ProtoNumber(3) val removed: Boolean,
)

@Serializable
data class BackupTrackLink(
    @ProtoNumber(1) val syncId: Long,
    @ProtoNumber(2) val mediaId: Long,
    @ProtoNumber(3) val revision: Long,
    @ProtoNumber(4) val removed: Boolean,
)

internal object BackupLinkPolicy {
    fun validCategories(manga: BackupManga, resolves: (Long) -> Boolean): Boolean {
        if (manga.categoryLinks.isEmpty()) return true
        val seen = HashSet<Long>()
        val active = manga.categories.toHashSet()
        return manga.categoryLinks.all {
            it.revision in 1 until Long.MAX_VALUE && it.order != -1L && seen.add(it.order) &&
                resolves(it.order) && it.removed == (it.order !in active)
        }
    }

    @Suppress("DEPRECATION")
    fun validTracks(manga: BackupManga): Boolean {
        if (manga.trackLinks.isEmpty()) return true
        val seen = HashSet<Pair<Long, Long>>()
        val active = manga.tracking.associate { track ->
            if (track.mediaIdInt != 0 && track.mediaId != 0L && track.mediaIdInt.toLong() != track.mediaId) return false
            track.syncId.toLong() to (track.mediaIdInt.takeIf { it != 0 }?.toLong() ?: track.mediaId)
        }
        return active.size == manga.tracking.size && manga.trackLinks.all {
            it.revision in 1 until Long.MAX_VALUE && it.mediaId != 0L && it.syncId.toInt().toLong() == it.syncId &&
                seen.add(it.syncId to it.mediaId) && it.removed == (active[it.syncId] != it.mediaId)
        }
    }

    // A tie is concurrent. Preserve an active link until a later explicit removal.
    fun category(a: BackupCategoryLink?, b: BackupCategoryLink?): BackupCategoryLink? = when {
        a == null -> b
        b == null -> a
        a.revision != b.revision -> if (a.revision > b.revision) a else b
        a.removed -> b
        else -> a
    }

    /** A later rebind must not discard proof that an earlier work was disconnected. */
    fun mergeTrackLinks(a: List<BackupTrackLink>, b: List<BackupTrackLink>): List<BackupTrackLink> {
        if (a.isEmpty()) return b
        if (b.isEmpty()) return a
        val byMedia = a.associateByTo(linkedMapOf()) { it.syncId to it.mediaId }
        for (edit in b) {
            val key = edit.syncId to edit.mediaId
            val old = byMedia[key]
            if (old == null || edit.revision > old.revision || (edit.revision == old.revision && !edit.removed)) {
                byMedia[key] = edit
            }
        }
        return byMedia.values.toList()
    }
}
// KMK <--
