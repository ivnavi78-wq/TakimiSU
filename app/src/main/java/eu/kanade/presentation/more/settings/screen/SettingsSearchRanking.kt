package eu.kanade.presentation.more.settings.screen

private val settingsSearchDashes = Regex("\\p{Pd}+")
private val settingsSearchWhitespace = Regex("\\s+")

private fun String.normalizedSettingsSearch(): String = lowercase()
    // KMK --> A phone keyboard can insert non-breaking spaces between the words of a query.
    .replace('ё', 'е')
    .replace('\u00a0', ' ')
    .replace('\u202f', ' ')
    // KMK <--
    .replace(settingsSearchDashes, "")
    .replace(settingsSearchWhitespace, " ")
    .trim()

/** Prefer direct setting names to incidental mentions in descriptions. */
internal fun settingsSearchRank(query: String, title: String, description: String): Int? =
    SettingsSearchQuery(query).rank(title, description)

/** Normalize the query once per search, not once per indexed preference. */
internal class SettingsSearchQuery(query: String) {
    private val key = query.normalizedSettingsSearch()
    private val terms = key.split(' ')

    fun rank(title: String, description: String): Int? {
        if (key.isEmpty()) return null

        val name = title.normalizedSettingsSearch()
        if (name == key) return 0
        if (name.startsWith(key)) return 1
        if (name.contains(key)) return 2

        if (terms.size > 1 && terms.all { name.contains(it) }) return 2

        val details = description.normalizedSettingsSearch()
        if (details.contains(key)) return 3
        if (terms.size > 1 && terms.all { name.contains(it) || details.contains(it) }) return 4
        return null
    }
}
