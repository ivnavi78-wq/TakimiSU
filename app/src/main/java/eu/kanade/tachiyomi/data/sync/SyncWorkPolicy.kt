package eu.kanade.tachiyomi.data.sync

/** Unique names and process-local callback validity, independent of Android WorkManager. */
internal object SyncWorkPolicy {
    const val TAG_JOB = "SyncDataJob"
    const val TAG_AUTO = "$TAG_JOB:auto"
    const val TAG_AUTO_NOW = "$TAG_JOB:auto:now"
    const val TAG_MANUAL = "$TAG_JOB:manual"
    const val TAG_BEFORE_LIBRARY_UPDATE = "$TAG_JOB:before-library-update"

    fun canContinueLibraryUpdate(chained: Boolean, stage: SyncStage): Boolean =
        chained && stage == SyncStage.LOCAL_SNAPSHOT

    data class Immediate(val name: String, val tags: Set<String>)

    fun immediate(manual: Boolean): Immediate =
        if (manual) {
            Immediate(TAG_MANUAL, setOf(TAG_JOB, TAG_MANUAL))
        } else {
            Immediate(TAG_AUTO_NOW, setOf(TAG_JOB, TAG_AUTO, TAG_AUTO_NOW))
        }

    // KMK --> Standalone requests are already addressed by name, including queued ones.
    fun cancelRunningById(periodic: Boolean, tags: Set<String>): Boolean =
        periodic || TAG_BEFORE_LIBRARY_UPDATE in tags
    // KMK <--

    fun canEnqueue(
        requestedEpoch: Long,
        currentEpoch: Long,
        requestedGeneration: Long,
        currentGeneration: Long,
        enabled: Boolean,
        running: Boolean,
    ): Boolean = requestedEpoch == currentEpoch && requestedGeneration == currentGeneration && enabled && !running
}
