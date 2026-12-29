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
        val seen = HashSet<Long>()
        val active = manga.tracking.associateBy { it.syncId.toLong() }
        return active.size == manga.tracking.size && manga.trackLinks.all {
            val track = active[it.syncId]
            it.revision in 1 until Long.MAX_VALUE && it.mediaId != 0L && it.syncId.toInt().toLong() == it.syncId &&
                seen.add(it.syncId) && if (track == null) {
                    it.removed
                } else {
                    !it.removed && (track.mediaId == 0L || track.mediaId == it.mediaId) &&
                        (track.mediaIdInt == 0 || track.mediaIdInt.toLong() == it.mediaId) &&
                        (track.mediaId != 0L || track.mediaIdInt != 0)
                }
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

    fun track(a: BackupTrackLink?, b: BackupTrackLink?, activeMediaId: Long?): BackupTrackLink? {
        fun BackupTrackLink.matches() = !removed || activeMediaId == null || mediaId == activeMediaId
        val left = a?.takeIf { it.matches() }
        val right = b?.takeIf { it.matches() }
        return when {
            left == null -> right
            right == null -> left
            left.revision != right.revision -> if (left.revision > right.revision) left else right
            left.removed != right.removed -> if (left.removed) right else left
            left.mediaId > right.mediaId -> left
            else -> right
        }
    }
}
// KMK <--
