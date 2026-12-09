package eu.kanade.tachiyomi.data.download

import java.text.Normalizer
import java.util.Locale

internal object MigrationDownloadCleanupPolicy {
    private fun normalized(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    /** Refuse ambiguous old paths as well as target paths, including case-only renames. */
    fun canRename(old: String, next: String, otherOwners: List<String>, siblings: List<String>): Boolean =
        hasExclusiveName(old, otherOwners) &&
            hasExclusiveName(next, otherOwners) &&
            hasExclusiveName(old, siblings) &&
            hasExclusiveName(next, siblings) &&
            hasExclusiveName(next, listOf(old))

    /** Conservative comparison of names already sanitized by DownloadProvider. */
    fun hasExclusiveName(name: String, otherNames: Iterable<String>): Boolean {
        if (name.isBlank() || name == "(invalid)") return false
        val key = normalized(name)
        return otherNames.none { normalized(it) == key || it.equals(name, ignoreCase = true) }
    }
}
