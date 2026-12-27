package tachiyomi.domain.manga.model

data class CustomMangaInfo(
    val id: Long,
    val title: String?,
    val author: String? = null,
    val artist: String? = null,
    val thumbnailUrl: String? = null,
    val description: String? = null,
    val genre: List<String>? = null,
    val status: Long? = null,
    // KMK --> Zero identifies an unversioned edit made before revision tracking.
    val modifiedAtMillis: Long = 0L,
) {
    val hasEdits: Boolean
        get() = title != null || author != null || artist != null || thumbnailUrl != null ||
            description != null || genre != null || status != null
}
// KMK <--

// KMK --> Include private fields in state equality without printing them in data class diagnostics.
data class EditSnapshot(internal val info: CustomMangaInfo) {
    override fun toString() = "EditSnapshot"
}
// KMK <--
