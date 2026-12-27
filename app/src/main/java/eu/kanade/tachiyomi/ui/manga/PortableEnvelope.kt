package eu.kanade.tachiyomi.ui.manga

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

// KMK -->
internal object PortableEnvelope {
    private val portableFields = setOf(
        "mangaMeta", "pageBookmarks", "bridges", "categoryRules", "frozenRecords", "bannerHashes",
        "bannerEntries", "marathonQueue", "dismissedDuplicatePairs", "radarBatchCategoryNames",
        "frozenCategoryName", "unconfirmedFrozenCount",
    )

    private val localFields = setOf(
        "notes", "ratings", "pinnedMangaIds", "customRadarQueries", "scanPresets", "mangaAutoScrollSpeeds",
        "chapterBridges", "scanlatorPins", "pinnedIds", "mangaNotes", "mangaRatings", "ignoredMangaIds",
    )

    fun hasPortableFields(root: JsonObject): Boolean = portableFields.any { it in root }

    /** Old prefs-only files may include empty local maps. Never silently report a populated local config as restored. */
    fun requireTransferable(root: JsonObject) {
        // A portable marker (even an empty mangaMeta) does not make populated local maps safe to ignore.
        require(
            localFields.all { key ->
                when (val value = root[key]) {
                    null, JsonNull -> true
                    is JsonArray -> value.isEmpty()
                    is JsonObject -> value.isEmpty()
                    else -> false
                }
            },
        ) { "Local-ID metadata requires the original library" }
    }
}
// KMK <--
