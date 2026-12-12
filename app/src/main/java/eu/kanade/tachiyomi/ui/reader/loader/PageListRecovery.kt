package eu.kanade.tachiyomi.ui.reader.loader

import tachiyomi.domain.chapter.service.ChapterIdentity

// KMK -->
internal object PageListRecovery {
    enum class Failure(val code: String) { MISSING_PAGES("missing_pages"), NULL_DATA("null_page_data") }

    /** Only called at the extension page-list boundary, never for the DB, cache or image decoder. */
    fun failure(error: Throwable): Failure? {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        return when {
            causes.any {
                val message = it.message.orEmpty()
                "Field 'pages' is required" in message && "missing" in message
            } -> Failure.MISSING_PAGES
            causes.any { it is NullPointerException } -> Failure.NULL_DATA
            else -> null
        }
    }

    data class Row(val url: String, val name: String, val number: Double, val team: String?, val memo: Any?)

    /** A refresh is read-only. Never switch teams, infer a split, or replay the same request. */
    fun replacement(old: Row, fresh: List<Row>, hasOffset: Boolean): Int? {
        val key = ChapterIdentity.identify(old.name, old.number)
        if (key.kind != ChapterIdentity.Kind.WHOLE && key.kind != ChapterIdentity.Kind.FRACTION) return null
        val matching = fresh.indices.filter { index ->
            val candidate = fresh[index]
            candidate.url.isNotBlank() && candidate.team?.trim().orEmpty() == old.team?.trim().orEmpty() &&
                candidate.name.trim() == old.name.trim() &&
                ChapterIdentity.compare(key, ChapterIdentity.identify(candidate.name, candidate.number)) == ChapterIdentity.Match.EXACT
        }.singleOrNull() ?: return null
        val next = fresh[matching]
        if (fresh.count { it.url == next.url } != 1) return null
        if (next.url == old.url) return matching.takeIf { next.memo != old.memo }
        return matching.takeUnless { hasOffset || fresh.any { it.url == old.url } }
    }
}

internal class PageListFailure(val reason: PageListRecovery.Failure, cause: Throwable) :
    IllegalStateException(reason.code, cause)
// KMK <--
