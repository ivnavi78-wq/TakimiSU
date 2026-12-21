package tachiyomi.domain.release.interactor

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.release.model.Release
import tachiyomi.domain.release.service.ReleaseService
import java.time.Instant
import java.time.temporal.ChronoUnit

class GetApplicationRelease(
    private val service: ReleaseService,
    private val preferenceStore: PreferenceStore,
) {

    private val lastChecked: Preference<Long> by lazy {
        preferenceStore.getLong(Preference.appStateKey("last_app_check"), 0)
    }

    suspend fun await(arguments: Arguments): Result {
        val now = Instant.now()

        // Limit checks to once every 3 days at most
        val nextCheckTime = Instant.ofEpochMilli(lastChecked.get()).plus(2, ChronoUnit.DAYS)
        if (!arguments.forceCheck && now.isBefore(nextCheckTime)) {
            return Result.NoNewUpdate
        }

        // KMK -->
        val releases = service.releaseNotes(arguments)
            .filter {
                !it.draft && (arguments.devVersionCode != null || !it.preRelease) &&
                    isNewVersion(
                        arguments.isPreview,
                        arguments.commitCount,
                        arguments.versionName,
                        it.version,
                        arguments.devVersionCode,
                    )
            }

        lastChecked.set(now.toEpochMilli())
        val latest = (
            if (arguments.devVersionCode != null) {
                releases.sortedByDescending { devRevision(it.version) ?: -1L }
            } else {
                releases
            }
            ).getLatest() ?: return Result.NoNewUpdate
        // KMK <--

        // Check if latest version is different from current version
        val isNewVersion = isNewVersion(
            isPreview = arguments.isPreview,
            commitCount = arguments.commitCount,
            versionName = arguments.versionName,
            versionTag = latest.version,
            devVersionCode = arguments.devVersionCode,
        )
        return when {
            isNewVersion -> Result.NewUpdate(latest)
            else -> Result.NoNewUpdate
        }
    }

    // KMK -->
    suspend fun awaitReleaseNotes(arguments: Arguments): Result {
        val releases = service.releaseNotes(arguments)
            .filter { !it.draft && if (arguments.devVersionCode != null) devRevision(it.version) != null else !it.preRelease && devRevision(it.version) == null }

        val ordered = if (arguments.devVersionCode != null) releases.sortedByDescending { devRevision(it.version) } else releases
        val latest = ordered.getLatest() ?: return Result.NoNewUpdate
        return Result.NewUpdate(latest)
    }
    // KMK <--

    /**
     * [isPreview] is if current version is Preview (beta) build
     *
     * [versionTag] is the version of new release
     *
     * Release (stable) version will compare with current's [versionName] ("v0.1.2")
     *
     * Preview (beta) version will compare with current's [commitCount] ("r1234")
     */
    private fun isNewVersion(
        isPreview: Boolean,
        commitCount: Int,
        versionName: String,
        versionTag: String,
        devVersionCode: Long? = null,
    ): Boolean {
        if (devVersionCode != null) return (devRevision(versionTag) ?: return false) > devVersionCode
        if (isPreview) {
            val revision = Regex("""^[rR]?(\d+)$""").matchEntire(versionTag.trim())
                ?.groupValues?.get(1)?.toIntOrNull() ?: return false
            return revision > commitCount
        }

        // Accept numeric release tags and ignore the installed build's commit suffix.
        val releasePattern = Regex("""^[vV]?(\d+(?:\.\d+){1,3})$""")
        val installedPattern = Regex("""^[vV]?(\d+(?:\.\d+){1,3})(?:[-+].*)?$""")
        val newSemVer = releasePattern.matchEntire(versionTag.trim())?.groupValues?.get(1)
            ?.split(".")?.map { it.toIntOrNull() ?: return false } ?: return false
        val oldSemVer = installedPattern.matchEntire(versionName.trim())?.groupValues?.get(1)
            ?.split(".")?.map { it.toIntOrNull() ?: return false } ?: return false
        for (index in 0 until maxOf(newSemVer.size, oldSemVer.size)) {
            val next = newSemVer.getOrElse(index) { 0 }
            val current = oldSemVer.getOrElse(index) { 0 }
            if (next != current) return next > current
        }
        return false
    }

    private fun devRevision(tag: String): Long? = Regex("""^takimi-dev-(\d+)$""")
        .matchEntire(tag)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it > 0 }?.toLong()

    data class Arguments(
        val isFoss: Boolean,
        /** If current version is Preview (beta) build */
        val isPreview: Boolean,
        /** Commit count of current version */
        val commitCount: Int,
        /** Current version name, could be version tag (v0.1.2) or commit count (r1234) */
        val versionName: String,
        /** Repository name */
        val repository: String,
        /** Force check for new update */
        val forceCheck: Boolean = false,
        val devVersionCode: Long? = null,
    )

    sealed interface Result {
        data class NewUpdate(val release: Release) : Result
        data object NoNewUpdate : Result
        data object OsTooOld : Result
    }
}

// KMK -->
internal fun List<Release>.getLatest(): Release? {
    return firstOrNull()
        ?.copy(
            info = joinToString("\r-----\r") {
                "## ${it.version}\r\r" +
                    it.info
            },
        )
}
// KMK <--
