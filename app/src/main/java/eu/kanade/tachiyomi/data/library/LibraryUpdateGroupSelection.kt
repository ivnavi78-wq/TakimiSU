package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.data.track.TrackStatus
import tachiyomi.domain.library.model.LibraryManga

// KMK -->
internal fun selectLibraryUpdateSourceGroup(library: List<LibraryManga>, groupExtra: String?): List<LibraryManga> {
    val sourceId = groupExtra?.toLongOrNull() ?: return emptyList()
    return library.filter { it.manga.source == sourceId }
}

/** Match the UI's union of normalized tracker statuses; only an empty union is untracked. */
internal fun matchesLibraryUpdateTrackingGroup(selectedStatus: Int, statuses: List<TrackStatus?>): Boolean {
    val recognized = statuses.filterNotNull()
    return if (recognized.isEmpty()) {
        selectedStatus == TrackStatus.OTHER.int
    } else {
        recognized.any { it.int == selectedStatus }
    }
}
// KMK <--
