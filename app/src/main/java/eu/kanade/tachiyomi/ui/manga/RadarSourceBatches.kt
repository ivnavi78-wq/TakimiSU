package eu.kanade.tachiyomi.ui.manga

// KMK -->
/** A complete manual scan can check two independent pairs in the same network window. */
internal fun <T> List<T>.radarSourceBatches(
    manual: Boolean,
    canStopAfterPair: Boolean,
    host: (T) -> String?,
): List<List<T>> {
    if (!manual || canStopAfterPair) return chunked(2)
    return chunked(4).flatMap { group ->
        // Unknown or repeated hosts retain the original request schedule.
        if (group.size > 2 && group.mapNotNull(host).distinct().size == group.size) {
            listOf(group)
        } else {
            group.chunked(2)
        }
    }
}
// KMK <--
