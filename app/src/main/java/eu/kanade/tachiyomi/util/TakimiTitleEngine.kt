package eu.kanade.tachiyomi.util

import tachiyomi.core.common.util.TakimiTitleEngine as SharedTitleEngine

/** Compatibility facade; matching and normalization are implemented only in core/common. */
object TakimiTitleEngine {
    fun normalize(raw: String): String = SharedTitleEngine.normalize(raw)

    fun compact(raw: String): String = SharedTitleEngine.compact(raw)

    enum class Match {
        NONE,
        COMPACT,
        NORMALIZED,
    }

    fun compare(first: String, second: String): Match =
        SharedTitleEngine.compare(first, second).toLocalMatch()

    fun bestMatch(first: Iterable<String>, second: Iterable<String>): Match =
        SharedTitleEngine.bestMatch(first, second).toLocalMatch()

    private fun SharedTitleEngine.Match.toLocalMatch(): Match = when (this) {
        SharedTitleEngine.Match.NONE -> Match.NONE
        SharedTitleEngine.Match.COMPACT -> Match.COMPACT
        SharedTitleEngine.Match.NORMALIZED -> Match.NORMALIZED
    }
}
