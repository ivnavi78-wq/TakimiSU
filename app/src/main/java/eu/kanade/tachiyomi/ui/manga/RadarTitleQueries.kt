package eu.kanade.tachiyomi.ui.manga

import tachiyomi.core.common.util.TakimiTitleEngine
import java.text.Normalizer
import java.util.Locale

// KMK -->
private const val MAX_TITLE_QUERIES = 7
private val querySpaces = Regex("""[\s\p{Z}]+""")
private val headingDivider = Regex("""\s+/\s+|\s*\|\s*""")
private val annotations = Regex("""\([^()]*\)|\[[^\[\]]*\]|\{[^{}]*\}""")
private val subtitle = Regex(""" (?:—|–|-) |: """)
private val trailingNumber = Regex("""(?:^| )(\d+)$""")

private fun String.cleanQuery(): String =
    Normalizer.normalize(this, Normalizer.Form.NFKC).replace(querySpaces, " ").trim()

private fun String.withoutYo(): String = replace('ё', 'е').replace('Ё', 'Е')

/** Discovery only. Never use a shortened query as evidence that two works match. */
internal fun radarTitleQueries(
    ogTitle: String,
    localTitle: String,
    altTitles: List<String> = emptyList(),
): List<String> {
    val headings = listOf(ogTitle, localTitle).map { it.cleanQuery() }
        .filter { TakimiTitleEngine.normalize(it).length >= 2 }
        .distinctBy { it.lowercase(Locale.ROOT) }
    val primary = headings.firstOrNull() ?: altTitles.firstOrNull { TakimiTitleEngine.normalize(it).length >= 2 }
        ?.cleanQuery() ?: return emptyList()
    val edition = TakimiTitleEngine.editionTags(primary)

    fun number(title: String): String? = trailingNumber.find(TakimiTitleEngine.normalize(title))?.groupValues?.get(1)
        ?.trimStart('0')?.ifEmpty { "0" }

    val installment = number(primary).takeUnless { edition.any { it.startsWith("season-") } }
    fun compatible(title: String): Boolean =
        TakimiTitleEngine.editionTags(title) == edition &&
            (installment == null || number(title) == installment) &&
            !TakimiTitleEngine.differentInstallments(primary, title)

    val exact = headings.filter(::compatible)
    val aliases = altTitles.map { it.cleanQuery() }
        .filter { TakimiTitleEngine.normalize(it).length >= 2 && compatible(it) }
        .sortedBy { title ->
            when {
                title.any { it in '\u0400'..'\u04ff' } -> 0
                title.any { it in 'a'..'z' || it in 'A'..'Z' } -> 1
                else -> 2
            }
        }
    val names = (exact + aliases).distinctBy { it.lowercase(Locale.ROOT) }
    val parts = names.flatMap { it.split(headingDivider).takeIf { pieces -> pieces.size > 1 }.orEmpty() }
        .filter(::compatible)
    val queries = linkedMapOf<String, String>()
    fun add(title: String) {
        if (queries.size == MAX_TITLE_QUERIES || TakimiTitleEngine.normalize(title).length < 2) return
        queries.putIfAbsent(title.lowercase(Locale.ROOT), title)
    }

    // Try full names before shortening. Keep room for sources indexing the original ё spelling.
    val spellings = exact.filter { it != it.withoutYo() }
    val fullNames = names + parts
    for (title in fullNames) {
        if (queries.size == MAX_TITLE_QUERIES - spellings.size) spellings.forEach(::add)
        add(title.withoutYo())
    }
    for (title in fullNames) add(title)
    for (title in names) {
        if (queries.size == MAX_TITLE_QUERIES) break
        val clean = title.replace(annotations, " ").cleanQuery().withoutYo()
        if (compatible(clean)) add(clean)
    }

    // Only shorten a lone unnumbered heading. Keep short words in their actual search order.
    if (names.size == 1 && parts.isEmpty() && edition.isEmpty() && primary.none(Char::isDigit)) {
        val short = primary.withoutYo().replace(annotations, " ").cleanQuery().split(subtitle, limit = 2).first()
        if (short.length >= 4) add(short)
        val words = short.split(' ')
        if (words.size >= 4) {
            add(words.take(3).joinToString(" "))
            add(words.takeLast(3).joinToString(" "))
        }
    }
    return queries.values.toList()
}
// KMK <--
