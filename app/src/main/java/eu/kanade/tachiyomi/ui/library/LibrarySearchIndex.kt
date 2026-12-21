package eu.kanade.tachiyomi.ui.library

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import tachiyomi.core.common.util.TakimiTitleEngine
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.declaredAliases

// KMK -->
/** Owned by one library collector. Cache only text, never the result rows, notes or source objects. */
internal class LibrarySearchIndex {
    private val entries = HashMap<Long, Entry>()
    private var retainedChars = 0

    fun clear() {
        entries.clear()
        retainedChars = 0
    }

    private class Result(val item: LibraryItem, val score: Int) {
        val sortKey = item.libraryManga.manga.title.lowercase()
    }

    suspend fun search(
        items: List<LibraryItem>,
        query: String,
        notes: Set<Long>,
        radarQueries: Map<Long, String>,
        sourceName: (Long) -> String,
    ): List<LibraryItem> {
        val normalized = TakimiTitleEngine.normalize(query)
        if (normalized.isEmpty()) return if (query.isBlank()) items else emptyList()
        val compact = normalized.replace(" ", "")
        val tokens = normalized.split(' ')
        val sources = HashMap<Long, String>()
        val genreNames = HashMap<String, String>()
        val results = ArrayList<Result>()
        val caller = currentCoroutineContext()
        caller.ensureActive()
        if (entries.isNotEmpty()) {
            val ids = items.mapTo(HashSet()) { it.id }
            entries.entries.removeAll { (id, row) ->
                if (id in ids) return@removeAll false
                retainedChars -= row.cost
                true
            }
        }
        for (item in items) {
            caller.ensureActive()
            val manga = item.libraryManga.manga
            val source = sources.getOrPut(manga.source) { TakimiTitleEngine.normalize(sourceName(manga.source)) }
            val row = entry(manga, radarQueries[manga.id].orEmpty(), genreNames)
            val score = row.score(normalized, compact, tokens, manga.id in notes, source)
            if (score > 0) results.add(Result(item, score))
        }
        caller.ensureActive()
        results.sortWith(compareByDescending<Result> { it.score }.thenBy { it.sortKey })
        return results.map { it.item }
    }

    private fun entry(manga: Manga, radar: String, genreNames: MutableMap<String, String>): Entry {
        val previous = entries[manga.id]
        if (previous != null) {
            if (previous.matches(manga, radar)) return previous
            entries.remove(manga.id)
            retainedChars -= previous.cost
        }
        val row = Entry(manga, radar, genreNames)
        // Oversized libraries and descriptions are still searched in full.
        if (entries.size < 4096 && row.cost <= 2_000_000 - retainedChars) {
            entries[manga.id] = row
            retainedChars += row.cost
        }
        return row
    }

    private class Entry(manga: Manga, private val radar: String, genreNames: MutableMap<String, String>) {
        private val rawTitle = manga.title
        private val original = manga.ogTitle
        private val description = manga.description
        private val originalDescription = manga.ogDescription
        private val rawAuthor = manga.author
        private val rawArtist = manga.artist
        private val rawGenres = manga.genre
        private val title = TakimiTitleEngine.normalize(rawTitle)
        private val originalTitle = if (rawTitle == original) title else TakimiTitleEngine.normalize(original)
        private val custom = TakimiTitleEngine.normalize(radar)
        private val aliases = manga.declaredAliases().map(TakimiTitleEngine::normalize)
        private val genres = rawGenres.orEmpty().map { genre ->
            genreNames.getOrPut(genre) { TakimiTitleEngine.normalize(genre) }
        }
        private val author = TakimiTitleEngine.normalize(rawAuthor.orEmpty())
        private val artist = if (rawAuthor == rawArtist) author else TakimiTitleEngine.normalize(rawArtist.orEmpty())
        private val variants = (listOf(title, originalTitle) + aliases).filter(String::isNotEmpty).distinct()
        private val compactVariants = variants.map { it.replace(" ", "") }
        private var synopsis: String? = null

        // Reserve space for the lazy synopsis as well as the title variants and their compact forms.
        val cost = description.orEmpty().length +
            (if (description == originalDescription) 0 else originalDescription.orEmpty().length) +
            variants.sumOf { it.length * 2 } + genres.sumOf { it.length } + author.length + artist.length + custom.length

        fun matches(manga: Manga, query: String) =
            rawTitle == manga.title && original == manga.ogTitle && description == manga.description &&
                originalDescription == manga.ogDescription && rawAuthor == manga.author && rawArtist == manga.artist &&
                rawGenres == manga.genre && radar == query

        fun score(query: String, compact: String, tokens: List<String>, note: Boolean, source: String): Int {
            var score = 0
            for (token in tokens) {
                score += when {
                    title.startsWith(token) || originalTitle.startsWith(token) -> 120
                    title.wordPrefix(token) || originalTitle.wordPrefix(token) -> 100
                    title.contains(token) || originalTitle.contains(token) -> 80
                    custom.contains(token) -> 75
                    aliases.any { it.wordPrefix(token) } -> 70
                    aliases.any { it.contains(token) } -> 58
                    note -> 52
                    genres.any { it.wordPrefix(token) } -> 46
                    source.wordPrefix(token) -> 42
                    author.wordPrefix(token) -> 32
                    artist.wordPrefix(token) -> 28
                    token.length >= 4 && normalizedSynopsis().wordPrefix(token) -> 15
                    else -> return titleFallback(query, compact)
                }
            }
            return score + when {
                title == query || originalTitle == query -> 100
                title.startsWith(query) || originalTitle.startsWith(query) -> 50
                title.contains(query) || originalTitle.contains(query) -> 25
                else -> 0
            }
        }

        private fun normalizedSynopsis(): String =
            synopsis ?: TakimiTitleEngine.normalize(description.orEmpty()).also { synopsis = it }

        private fun titleFallback(query: String, compact: String): Int {
            if (compact.length >= 4 && compactVariants.any { it.contains(compact) }) return 45
            if (query.length !in 5..256) return 0
            var best = 0.0
            for (variant in variants) {
                if (variant.length !in 5..256) continue
                // Even with perfect token overlap, 0.8 * edit + 0.2 cannot reach 0.72 below this ratio.
                if (minOf(variant.length, query.length) * 100 < maxOf(variant.length, query.length) * 65) continue
                best = maxOf(best, TakimiTitleEngine.similarity(query, variant).score)
            }
            return if (best >= 0.72) (best * 40).toInt() else 0
        }

        private fun String.wordPrefix(token: String): Boolean {
            var index = indexOf(token)
            while (index >= 0) {
                if (index == 0 || !this[index - 1].isLetterOrDigit()) return true
                index = indexOf(token, index + 1)
            }
            return false
        }
    }
}
// KMK <--
