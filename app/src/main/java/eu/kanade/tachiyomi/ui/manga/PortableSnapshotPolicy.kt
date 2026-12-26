package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.ui.library.FrozenIdentityPolicy
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

/** Structural checks before the first restore mutation; legacy missing references are resolved later. */
internal object PortableSnapshotPolicy {
    /** Missing schema is the historical v1 JSON convention; explicit malformed values are not v1. */
    fun schemaVersion(root: JsonObject, defaultVersion: Int = 1): Int {
        val raw = root["schemaVersion"] ?: return defaultVersion
        val version = (raw as? JsonPrimitive)?.intOrNull
        require(version != null && version in 1..TakimiBackupManager.CURRENT_SCHEMA_VERSION) {
            "Invalid backup schema"
        }
        return version
    }

    fun validateApp(root: JsonObject) {
        val raw = root["app"] ?: return
        require(raw is JsonPrimitive && raw.isString && raw.content == TakimiBackupManager.APP_SIGNATURE) {
            "Unexpected backup application"
        }
    }

    fun validatePrefs(prefs: TakimiPrefBundle) {
        val keys = prefs.booleans.keys + prefs.ints.keys + prefs.floats.keys + prefs.strings.keys + prefs.stringSets.keys
        val count = prefs.booleans.size + prefs.ints.size + prefs.floats.size + prefs.strings.size + prefs.stringSets.size
        require(keys.size == count) { "Backup preference has multiple types" }
        require(prefs.floats.values.all { it.isFinite() }) { "Non-finite backup preference" }
    }

    /** Bounds taken from the corresponding runtime consumers, not just current UI choices. */
    fun acceptSettingValue(key: String, value: Any?): Boolean = when (key) {
        SourceRadar.MAX_SOURCES_PREF_KEY -> value is Int && value in 1..30
        "takimisu_reader_night_start_hour_v1", "takimisu_reader_night_end_hour_v1" ->
            value is Int && value in 0..23
        "takimisu_reader_auto_retry_count_v1" -> value is Int && value in 0..20
        "takimisu_update_concurrent_sources_v1" -> value is Int && value in 3..16
        // KMK --> Zero is the supported adaptive mode, not an invalid fixed worker count.
        TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY -> value is Int && value in 0..4
        // KMK <--
        // KMK -->
        TakimiUpdateAccelerator.MANGA_TIMEOUT_SEC_KEY ->
            value is Int && (value == eu.kanade.tachiyomi.data.library.LibraryFetchBudget.AUTO || value == 0 || value in 8..120)
        // KMK <--
        "takimisu_update_cb_threshold_v1" -> value is Int && value in 2..10
        "takimisu_autoscroll_text_cruise_strength_v1" -> value is Int && value in 0..2
        "takimisu_audit_stale_days_v1" -> value is Int && value in 14..730
        "takimisu_download_cleanup_keep_last_v1" -> value is Int && value in 0..20
        "takimisu_reader_autoscroll_speed_v1", "takimisu_autoscroll_slot_1_v1",
        "takimisu_autoscroll_slot_2_v1", "takimisu_autoscroll_slot_3_v1",
        ->
            value is Float && value in 0.4f..6.0f
        "takimisu_reader_night_alpha_v1" -> value is Float && value in 0.05f..0.65f
        "takimisu_scan_manual_contrast_v1" -> value is Float && value in 0.70f..1.50f
        "takimisu_scan_manual_saturation_v1" -> value is Float && value in 0f..1.80f
        "takimisu_scan_manual_warmth_v1" -> value is Float && value in -30f..30f
        else -> value !is Float || value.isFinite()
    }

    /** A legacy record can be exported only when available identity fields agree and its shelf corroborates it. */
    fun acceptFrozenIdentity(
        recordedSource: Long?,
        recordedUrl: String?,
        actualSource: Long,
        actualUrl: String,
        favorite: Boolean,
        onRecordedShelf: Boolean,
    ): Boolean = FrozenIdentityPolicy.accept(recordedSource, recordedUrl, actualSource, actualUrl, favorite, onRecordedShelf)

    /** Only a donor with a stored stable identity may be recreated, never a metadata owner. */
    fun canRecoverShadowDonor(requiredOwner: Boolean, localRowExists: Boolean, url: String, exactMatches: Int): Boolean =
        !requiredOwner && !localRowExists && url.isNotBlank() && exactMatches in 0..1

    /** Stable, count-only diagnostics; never put titles, URLs or local IDs in notifications. */
    class IncompleteExport(val reasons: Map<String, Int>) :
        IllegalStateException("Portable backup contains unresolved references") {
        val missingReferences: Int get() = reasons.values.sum()
    }

    fun requireCompleteExport(missingReferences: Int) =
        requireCompleteExport(mapOf("unspecified" to missingReferences))

    fun requireCompleteExport(reasons: Map<String, Int>) {
        val positive = reasons.filterValues { it > 0 }
        if (positive.isNotEmpty()) throw IncompleteExport(positive)
    }

    fun validate(snapshot: TakimiPortableTachibkSnapshot) {
        require(snapshot.schemaVersion in 2..TakimiBackupManager.CURRENT_SCHEMA_VERSION) { "Unsupported portable backup version" }
        require(snapshot.app == TakimiBackupManager.APP_SIGNATURE) { "Unexpected portable backup application" }
        require(snapshot.unconfirmedFrozenCount >= 0) { "Invalid unconfirmed frozen count" }
        validatePrefs(snapshot.prefs)
        require(snapshot.mangaMeta.groupBy { it.sourceId to it.url }.values.all { it.distinct().size == 1 }) {
            "Conflicting portable manga metadata"
        }
        require(snapshot.bridges.groupBy { it.primarySourceId to it.primaryUrl }.values.all { it.size == 1 }) {
            "Duplicate portable bridge primary"
        }
        require(snapshot.bridges.groupBy { it.bridgeSourceId to it.bridgeUrl }.values.all { it.size == 1 }) {
            "Duplicate portable bridge donor"
        }
        val primaries = snapshot.bridges.map { it.primarySourceId to it.primaryUrl }.toSet()
        val donors = snapshot.bridges.map { it.bridgeSourceId to it.bridgeUrl }.toSet()
        require(primaries.intersect(donors).isEmpty()) { "Overlapping portable bridge ownership" }
        require(
            snapshot.bridges.all { bridge ->
                bridge.primaryUrl.isNotBlank() && bridge.bridgeUrl.isNotBlank() &&
                    bridge.maxBridgedChapter.isFinite() && bridge.maxReadBridgedChapter.isFinite() &&
                    bridge.readChapterNumbers.all { it.isFinite() && it >= 0.0 }
            },
        ) { "Invalid portable bridge data" }
    }
}
