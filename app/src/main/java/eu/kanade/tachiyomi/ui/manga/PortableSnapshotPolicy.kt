package eu.kanade.tachiyomi.ui.manga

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

    /** Stable, count-only diagnostics; never put titles, URLs or local IDs in notifications. */
    class IncompleteExport(val missingReferences: Int) :
        IllegalStateException("Portable backup contains unresolved references")

    fun requireCompleteExport(missingReferences: Int) {
        if (missingReferences > 0) throw IncompleteExport(missingReferences)
    }

    fun validate(snapshot: TakimiPortableTachibkSnapshot) {
        require(snapshot.schemaVersion in 2..TakimiBackupManager.CURRENT_SCHEMA_VERSION) { "Unsupported portable backup version" }
        require(snapshot.app == TakimiBackupManager.APP_SIGNATURE) { "Unexpected portable backup application" }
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
        require(snapshot.bridges.all { bridge ->
            bridge.primaryUrl.isNotBlank() && bridge.bridgeUrl.isNotBlank() &&
                bridge.maxBridgedChapter.isFinite() && bridge.maxReadBridgedChapter.isFinite() &&
                bridge.readChapterNumbers.all { it.isFinite() && it >= 0.0 }
        }) { "Invalid portable bridge data" }
    }
}
