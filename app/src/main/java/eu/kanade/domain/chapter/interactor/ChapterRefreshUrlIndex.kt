package eu.kanade.domain.chapter.interactor

/**
 * Preserve legacy URL matching exactly: first existing row wins, and removal
 * membership uses the source URLs before prepareNewChapter callbacks.
 * This does not repair ambiguous database identities.
 */
internal class ChapterRefreshUrlIndex<T>(
    existing: List<T>,
    incoming: List<T>,
    url: (T) -> String,
) {
    private val existingByUrl = buildMap {
        existing.forEach { putIfAbsent(url(it), it) }
    }
    val removed: List<T> = incoming.mapTo(HashSet(), url).let { urls ->
        existing.filterNot { url(it) in urls }
    }

    fun firstExisting(url: String): T? = existingByUrl[url]
}
