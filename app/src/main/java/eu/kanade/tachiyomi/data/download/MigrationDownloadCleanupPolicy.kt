package eu.kanade.tachiyomi.data.download

import java.text.Normalizer
import java.util.Locale

internal object MigrationDownloadCleanupPolicy {
    private fun normalized(name: String): String =
        Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT)

    /** Conservative comparison of names already sanitized by DownloadProvider. */
    fun hasExclusiveName(name: String, otherNames: Iterable<String>): Boolean {
        if (name.isBlank() || name == "(invalid)") return false
        val key = normalized(name)
        return otherNames.none { normalized(it) == key || it.equals(name, ignoreCase = true) }
    }
}
