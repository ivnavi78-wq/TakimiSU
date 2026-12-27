package mihon.feature.migration.list.search

import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import tachiyomi.core.common.util.QuerySanitizer.sanitize
import tachiyomi.core.common.util.TakimiTitleEngine
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

typealias SearchAction<T> = suspend (String) -> List<T>

abstract class BaseSmartSearchEngine<T>(
    private val extraSearchParams: String? = null,
    private val eligibleThreshold: Double = MIN_ELIGIBLE_THRESHOLD,
) {

    protected abstract fun getTitle(result: T): String

    protected open fun candidateKey(result: T): Any? = result

    protected open fun rejectAmbiguousResults(): Boolean = false

    protected suspend fun regularSearch(
        searchAction: SearchAction<T>,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): T? {
        val refs = (listOf(title) + referenceTitles)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (refs.isEmpty()) return null
        return baseSearch(searchAction, refs.take(5)) { candidate ->
            val candTitle = getTitle(candidate)
            if (candTitle.isBlank()) 0.0 else refs.maxOf { ref -> TakimiTitleEngine.similarity(ref, candTitle).score }
        }
    }

    protected suspend fun deepSearch(
        searchAction: SearchAction<T>,
        title: String,
        referenceTitles: List<String> = emptyList(),
    ): T? {
        val cleanedTitle = cleanDeepSearchTitle(title)
        val refs = (listOf(title) + referenceTitles)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        if (refs.isEmpty()) return null

        // Query shortening is useful for discovery, but never for identity scoring.
        val queries = (refs.take(5) + getDeepSearchQueries(cleanedTitle))
            .filter { it.isNotBlank() }
            .distinct()
            .take(10)
        return baseSearch(searchAction, queries) { candidate ->
            val candidateTitle = getTitle(candidate)
            refs.maxOf { ref -> TakimiTitleEngine.similarity(ref, candidateTitle).score }
        }
    }

    private suspend fun baseSearch(
        searchAction: SearchAction<T>,
        queries: List<String>,
        calculateDistance: (T) -> Double,
    ): T? {
        // KMK -->
        val suffix = extraSearchParams?.trim().orEmpty()
        val sanitized = queries.map { query ->
            (if (suffix.isEmpty()) query else "$query $suffix").sanitize()
        }.filter { it.isNotBlank() }.distinctBy { it.lowercase(Locale.ROOT) }
        val scores = ConcurrentHashMap<String, Double>()
        // A long title may generate ten queries. Do not let a slow extension fill all workers.
        val gate = Semaphore(2)
        val eligibleManga = coroutineScope {
            sanitized.map { query ->
                async(Dispatchers.Default) {
                    gate.withPermit { searchAction(query) }
                        .map { entry ->
                            val score = scores.computeIfAbsent(getTitle(entry)) { calculateDistance(entry) }
                            SearchEntry(entry, score)
                        }
                        // KMK <--
                        .filter { it.distance >= eligibleThreshold }
                }
            }
                .awaitAll().flatten()
        }

        val ranked = eligibleManga.groupBy { candidateKey(it.entry) }
            .values.mapNotNull { group -> group.maxByOrNull { it.distance } }
            .sortedByDescending { it.distance }
        val best = ranked.firstOrNull() ?: return null
        val runnerUp = ranked.getOrNull(1)
        if (rejectAmbiguousResults() && runnerUp != null && best.distance - runnerUp.distance < 0.02) {
            return null
        }
        return best.entry
    }

    private fun cleanDeepSearchTitle(title: String): String {
        val preTitle = title.lowercase(Locale.getDefault())

        // Remove text in brackets
        var cleanedTitle = removeTextInBrackets(preTitle, true)
        if (cleanedTitle.length <= 5) { // Title is suspiciously short, try parsing it backwards
            cleanedTitle = removeTextInBrackets(preTitle, false)
        }

        // Strip chapter reference RU
        cleanedTitle = cleanedTitle.replace(chapterRefCyrillicRegexp, " ").trim()

        // Strip non-special characters
        val cleanedTitleEng = cleanedTitle
            .replace(titleRegex, " ")
            .replace(consecutiveSpacesRegex, " ")
            .trim()

        // Do not strip foreign language letters if cleanedTitle is too short
        cleanedTitle = if (cleanedTitleEng.length <= 5) {
            cleanedTitle.replace(titleCyrillicRegex, " ")
        } else {
            cleanedTitleEng
        }

        // Strip splitters and consecutive spaces
        cleanedTitle = cleanedTitle.trim().replace(" - ", " ").replace(consecutiveSpacesRegex, " ").trim()

        return cleanedTitle
    }

    private fun removeTextInBrackets(text: String, readForward: Boolean): String {
        val openingChars = if (readForward) "([<{" else ")]}>"
        val closingChars = if (readForward) ")]}>" else "([<{"
        var depth = 0

        // KMK -->
        val result = buildString {
            for (char in (if (readForward) text else text.reversed())) {
                when {
                    char in openingChars -> depth++
                    char in closingChars && depth > 0 -> {
                        depth-- // Avoid depth going negative on mismatched closing
                        // Unmatched closing bracket (depth = 0) -> treat as normal text
                    }
                    else -> if (depth == 0) {
                        append(char)
                    }
                }
            }
        }
        // If reading backward, the result is reversed
        return if (readForward) result else result.reversed()
        // KMK <--
    }

    private fun getDeepSearchQueries(cleanedTitle: String): List<String> {
        val splitCleanedTitle = cleanedTitle.split(" ")
        val splitSortedByLargest = splitCleanedTitle.sortedByDescending { it.length }

        if (splitCleanedTitle.isEmpty()) {
            return emptyList()
        }

        // Search cleaned title
        // Search two largest words
        // Search largest word
        // Search first two words
        // Search first word
        val searchQueries = listOf(
            listOf(cleanedTitle),
            splitSortedByLargest.take(2),
            splitSortedByLargest.take(1),
            splitCleanedTitle.take(2),
            splitCleanedTitle.take(1),
        )

        return searchQueries
            .map { it.joinToString(" ").trim() }
            .distinct()
    }

    companion object {
        const val MIN_ELIGIBLE_THRESHOLD = 0.4

        private val titleRegex = Regex("[^a-zA-Z0-9- ]")
        private val titleCyrillicRegex = Regex("[^\\p{L}0-9- ]")
        private val consecutiveSpacesRegex = Regex(" +")
        private val chapterRefCyrillicRegexp = Regex("""((- часть|- глава) \d*)""")
    }
}

data class SearchEntry<T>(val entry: T, val distance: Double)

// KMK -->
/** Speculate only on read-only catalog searches. Verify and persist in the user's order. */
internal suspend fun <S, H : Any, R : Any> firstVerifiedInOrder(
    sources: List<S>,
    discover: suspend (S) -> H?,
    verify: suspend (S, H) -> R?,
): R? = coroutineScope {
    val pending = ArrayDeque<Deferred<H?>>()
    val remaining = sources.iterator()
    fun enqueue() {
        if (!remaining.hasNext()) return
        val source = remaining.next()
        pending.addLast(async { discover(source) })
    }
    repeat(3) { enqueue() }
    try {
        for (source in sources) {
            val hit = pending.removeFirst().await()
            if (hit != null) {
                val confirmed = verify(source, hit)
                if (confirmed != null) return@coroutineScope confirmed
            }
            enqueue()
        }
        null
    } finally {
        pending.forEach { it.cancel() }
    }
}
// KMK <--
