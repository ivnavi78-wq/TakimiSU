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
        if (!evidence.confirmed) return false
        val left = expectedTitles.firstOrNull() ?: return false
        val right = actualTitles.firstOrNull() ?: return false
        if (TakimiTitleEngine.editionTags(left) != TakimiTitleEngine.editionTags(right)) return false
        if (actualTitles.any { TakimiTitleEngine.differentInstallments(left, it) } ||
            expectedTitles.any { TakimiTitleEngine.differentInstallments(right, it) }
        ) {
            return false
        }
        if (evidence.hasCreatorAgreement) return true
        // A single shared secondary name may belong to an entire franchise.
        val names = expectedTitles.mapTo(hashSetOf(), TakimiTitleEngine::normalize)
        val common = actualTitles.map(TakimiTitleEngine::normalize).filter { it.isNotBlank() && it in names }.toSet()
        return common.size >= 2 || TakimiTitleEngine.normalize(left) in common || TakimiTitleEngine.normalize(right) in common
        // KMK <--
    }
}
