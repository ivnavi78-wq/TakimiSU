package eu.kanade.presentation.more.settings.screen

private val settingsSearchDashes = Regex("\\p{Pd}+")
private val settingsSearchWhitespace = Regex("\\s+")

private fun String.normalizedSettingsSearch(): String = lowercase()
    .replace('ё', 'е')
    .replace(settingsSearchDashes, "")
    .replace(settingsSearchWhitespace, " ")
    .trim()

/** Prefer direct setting names to incidental mentions in descriptions. */
internal fun settingsSearchRank(query: String, title: String, description: String): Int? {
    val key = query.normalizedSettingsSearch()
    if (key.isEmpty()) return null

    val name = title.normalizedSettingsSearch()
    if (name == key) return 0
    if (name.startsWith(key)) return 1
    if (name.contains(key)) return 2

    val terms = key.split(' ')
    if (terms.size > 1 && terms.all { name.contains(it) }) return 2

    val details = description.normalizedSettingsSearch()
    if (details.contains(key)) return 3
    if (terms.size > 1 && terms.all { name.contains(it) || details.contains(it) }) return 4
    return null
}
