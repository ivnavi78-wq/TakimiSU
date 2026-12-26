package eu.kanade.tachiyomi.data.download

import java.text.Normalizer
import java.util.Locale

internal object MigrationDownloadCleanupPolicy {
    // KMK -->
    // Cloud and removable volumes can fold case and discard trailing spaces or dots.
    internal fun nameKey(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC).trimEnd(' ', '.').uppercase(Locale.ROOT)
    // KMK <--

    /** Refuse ambiguous old paths as well as target paths, including case-only renames. */
    fun canRename(old: String, next: String, otherOwners: List<String>, siblings: List<String>): Boolean =
        hasExclusiveName(old, otherOwners) &&
            hasExclusiveName(next, otherOwners) &&
            hasExclusiveName(old, siblings) &&
            hasExclusiveName(next, siblings) &&
            hasExclusiveName(next, listOf(old))

    /** Conservative comparison of names already sanitized by DownloadProvider. */
    fun hasExclusiveName(name: String, otherNames: Iterable<String>): Boolean {
        // KMK -->
        val key = nameKey(name)
        if (key.isBlank() || key == "(INVALID)" || '/' in key || '\\' in key || '\u0000' in key) return false
        // KMK <--
        return otherNames.none { nameKey(it) == key || it.equals(name, ignoreCase = true) }
    }
}
