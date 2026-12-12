package eu.kanade.tachiyomi.ui.manga

import tachiyomi.core.common.util.TakimiTitleEngine

internal object RadarIdentityPolicy {
    fun accepts(
        expectedTitles: Iterable<String>,
        actualTitles: Iterable<String>,
        expectedAuthor: String?,
        actualAuthor: String?,
        expectedArtist: String?,
        actualArtist: String?,
    ): Boolean {
        val evidence = TakimiTitleEngine.identityEvidence(
            expectedTitles,
            actualTitles,
            expectedAuthor,
            actualAuthor,
            expectedArtist,
            actualArtist,
        )
        // KMK -->
        return evidence.confirmed
        // KMK <--
    }
}
