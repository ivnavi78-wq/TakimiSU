package eu.kanade.tachiyomi.ui.manga

/** Structural checks before the first restore mutation; legacy missing references are resolved later. */
internal object PortableSnapshotPolicy {
    fun validate(snapshot: TakimiPortableTachibkSnapshot) {
        require(snapshot.schemaVersion in 2..TakimiBackupManager.CURRENT_SCHEMA_VERSION) { "Unsupported portable backup version" }
        require(snapshot.app == TakimiBackupManager.APP_SIGNATURE) { "Unexpected portable backup application" }
        require(snapshot.mangaMeta.groupBy { it.sourceId to it.url }.values.all { it.distinct().size == 1 }) {
            "Conflicting portable manga metadata"
        }
        require(snapshot.bridges.groupBy { it.primarySourceId to it.primaryUrl }.values.all { it.size == 1 }) {
            "Duplicate portable bridge primary"
        }
        require(snapshot.bridges.groupBy { it.bridgeSourceId to it.bridgeUrl }.values.all { it.size == 1 }) {
            "Duplicate portable bridge donor"
        }
        require(snapshot.bridges.none { it.primarySourceId == it.bridgeSourceId && it.primaryUrl == it.bridgeUrl }) {
            "Self-referencing portable bridge"
        }
    }
}
