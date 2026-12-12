package eu.kanade.tachiyomi.ui.reader

import kotlinx.serialization.Serializable

// KMK -->
@Serializable
data class BannerHashEntry(
    val hash: Long,
    val label: String = "",
    val addedAtMillis: Long = System.currentTimeMillis(),
    val scanlator: String = "",
    val edgeOnly: Boolean = false,
)

internal fun isBannerEdge(index: Int, total: Int): Boolean =
    index in 0 until total && (index < 2 || index >= total - 2)

internal fun BannerHashEntry.appliesTo(group: String?, atEdge: Boolean): Boolean =
    (!edgeOnly || atEdge) && (scanlator.isBlank() || scanlator.trim().equals(group?.trim(), ignoreCase = true))

internal fun BannerHashEntry.matchesHash(candidate: Long): Boolean =
    if (scanlator.isBlank()) hash == candidate else (hash xor candidate).countOneBits() <= 3

internal fun BannerHashEntry.covers(newRule: BannerHashEntry): Boolean =
    edgeOnly == newRule.edgeOnly && scanlator.trim().equals(newRule.scanlator.trim(), ignoreCase = true) &&
        matchesHash(newRule.hash)

internal fun List<BannerHashEntry>.withoutRule(selected: BannerHashEntry): List<BannerHashEntry>? {
    val index = indexOf(selected)
    if (index == -1) return null
    return toMutableList().apply { removeAt(index) }
}

internal enum class BannerEdit { SAVED, ALREADY_COVERED, STALE, FAILED, UNAVAILABLE }
// KMK <--
