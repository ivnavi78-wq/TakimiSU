package tachiyomi.domain.release.model

/**
 * Contains information about the latest release.
 */
data class Release(
    val version: String,
    val info: String,
    val releaseLink: String,
    val downloadLink: String,
    // KMK -->
    val preRelease: Boolean = false,
    val draft: Boolean = false,
    val assetDigest: String? = null,
    // KMK <--
)

// KMK -->
/** Only the five artifact names published by the test channel can supply an update. */
fun selectDevApk(assets: List<Pair<String, String>>, supportedAbis: List<String>): String? {
    val ordered = supportedAbis.filter { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86") } + "universal"
    return ordered.firstNotNullOfOrNull { abi ->
        val name = "TakimiSU-dev-$abi.apk"
        assets.singleOrNull { it.first.equals(name, ignoreCase = true) }?.second?.takeIf { it.isNotBlank() }
    }
}
// KMK <--
