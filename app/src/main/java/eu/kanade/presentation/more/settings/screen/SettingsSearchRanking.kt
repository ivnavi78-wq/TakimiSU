package eu.kanade.presentation.more.settings.screen

/** Prefer direct setting names to incidental mentions in descriptions. */
internal fun settingsSearchRank(query: String, title: String, description: String): Int? {
    val key = query.trim()
    if (key.isEmpty()) return null
    return when {
        title.equals(key, ignoreCase = true) -> 0
        title.startsWith(key, ignoreCase = true) -> 1
        title.contains(key, ignoreCase = true) -> 2
        description.contains(key, ignoreCase = true) -> 3
        else -> null
    }
}
