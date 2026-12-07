package eu.kanade.tachiyomi.util

import java.text.Normalizer
import java.util.Locale

/**
 * Shared title keys. These are matching signals, not proof of work identity.
 * Keep subtitles, edition words and numbers; never translate or strip them here.
 */
object TakimiTitleEngine {
    private val separators = Regex("[^\\p{L}\\p{M}\\p{N}]+")
    private val whitespace = Regex("\\s+")

    fun normalize(raw: String): String =
        Normalizer.normalize(raw, Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT)
            .replace('ё', 'е')
            .replace(separators, " ")
            .replace(whitespace, " ")
            .trim()

    fun compact(raw: String): String = normalize(raw).replace(" ", "")

    enum class Match {
        NONE,
        COMPACT,
        NORMALIZED,
    }

    fun compare(first: String, second: String): Match {
        val a = normalize(first)
        val b = normalize(second)
        if (a.isEmpty() || b.isEmpty()) return Match.NONE
        if (a == b) return Match.NORMALIZED
        val ac = a.replace(" ", "")
        val bc = b.replace(" ", "")
        // Compact equality is weaker: different word boundaries can change meaning.
        return if (ac.length >= 6 && ac == bc) Match.COMPACT else Match.NONE
    }

    fun bestMatch(first: Iterable<String>, second: Iterable<String>): Match {
        val right = second.toList()
        var best = Match.NONE
        for (a in first) {
            for (b in right) {
                val match = compare(a, b)
                if (match == Match.NORMALIZED) return match
                if (match.ordinal > best.ordinal) best = match
            }
        }
        return best
    }
}
