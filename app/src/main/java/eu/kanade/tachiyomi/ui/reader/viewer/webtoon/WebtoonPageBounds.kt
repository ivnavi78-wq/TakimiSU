package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

// KMK -->
/** The last visible page end wins, or a page covering the entire viewport. */
internal fun isWebtoonPageCandidate(childStart: Int, childEnd: Int, start: Int, end: Int): Boolean =
    start < end && childStart < childEnd && childEnd > start && (childEnd <= end || childStart <= start)
// KMK <--
