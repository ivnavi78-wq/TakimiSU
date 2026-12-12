package eu.kanade.tachiyomi.ui.manga

// KMK -->
/** A substring is not a transferred note. A full paragraph still counts after a later manual edit. */
internal fun mergeMigrationNotes(destination: String, original: String): String = when {
    original.isBlank() -> destination
    destination.isBlank() -> original
    original == destination || "\n\n$original\n\n" in "\n\n$destination\n\n" -> destination
    else -> "$destination\n\n$original"
}
// KMK <--
