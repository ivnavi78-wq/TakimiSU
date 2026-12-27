package eu.kanade.tachiyomi.ui.manga

// KMK -->
internal fun RadarMatch.withAlternative(alt: RadarAlternative) = copy(
    sourceId = alt.sourceId,
    sourceName = alt.sourceName,
    remoteMaxChapter = alt.remoteMaxChapter,
    aheadBy = alt.aheadBy,
    remoteUrl = alt.remoteUrl,
    remoteTitle = alt.remoteTitle,
    remoteThumbnailUrl = alt.remoteThumbnailUrl,
    coveredMissingChapters = alt.coveredMissingChapters,
)

/** Card-only results. The full catalogue owns persisted badges and automatic repair. */
internal data class RadarCardResults(val match: RadarMatch?, val review: RadarReview?) {
    private fun RadarMatch.links() = alternatives.ifEmpty {
        listOf(RadarAlternative(sourceId, sourceName, remoteMaxChapter, aheadBy, remoteUrl, remoteTitle, remoteThumbnailUrl, coveredMissingChapters))
    }

    fun withPanel(panel: RadarMatch?, panelReview: RadarReview?, overflowSource: Long? = null): RadarCardResults {
        if (panel == null && panelReview == null && overflowSource == null) return this
        val incoming = panel ?: panelReview?.candidate
        val original = match ?: review?.candidate
        if (original != null && incoming != null &&
            (original.mangaId != incoming.mangaId || original.currentMaxChapter != incoming.currentMaxChapter)
        ) {
            return this
        }
        val base = original ?: incoming ?: return this
        val notices = listOfNotNull(review, panelReview)
        val order = compareByDescending<RadarAlternative> { it.aheadBy }
            .thenByDescending { it.coveredMissingChapters.size }
            .thenByDescending { it.remoteMaxChapter }
        val unique = listOfNotNull(match, panel).sortedByDescending { it.checkedAtMillis }
            .flatMap { it.links() }
            .filterNot { it.sourceId == overflowSource }
            .distinctBy { it.sourceId to it.remoteUrl }
            .sortedWith(order)
        // Use the same precedence as a joint lookup. A replacement with no extra chapters
        // must not suppress the only confirmed continuation or gap fill on that site.
        val candidates = unique.filter { link ->
            link.aheadBy > 0 || link.coveredMissingChapters.isNotEmpty() || unique.none {
                it.sourceId == link.sourceId &&
                    (it.aheadBy > 0 || it.coveredMissingChapters.isNotEmpty() || it.remoteMaxChapter > link.remoteMaxChapter)
            }
        }
        // Two independent lookups can each find a different, individually plausible address.
        val disputed = notices.filter { it.reason == RadarReviewReason.MULTIPLE_LINKS }
            .flatMap { it.candidate.links() }
        val conflicts = candidates.groupingBy { it.sourceId }.eachCount().filterValues { it > 1 }.keys +
            disputed.map { it.sourceId }
        val links = candidates.filterNot { it.sourceId in conflicts }
        val winner = links.firstOrNull()?.let { (match ?: panel ?: base).withAlternative(it).copy(alternatives = links) }
        val choices = (disputed + candidates.filter { it.sourceId in conflicts })
            .distinctBy { it.sourceId to it.remoteUrl }
            .map { it.copy(aheadBy = 0, coveredMissingChapters = emptyList()) }
        val warning = if (choices.isNotEmpty()) {
            RadarReview(base.withAlternative(choices.first()).copy(alternatives = choices), RadarReviewReason.MULTIPLE_LINKS)
        } else {
            notices.filter { winner == null || (it.candidate.sourceId != winner.sourceId && it.candidate.remoteMaxChapter > winner.continuationEnd) }
                .maxByOrNull { it.candidate.remoteMaxChapter }
        }
        return RadarCardResults(winner, warning)
    }
}
// KMK <--
