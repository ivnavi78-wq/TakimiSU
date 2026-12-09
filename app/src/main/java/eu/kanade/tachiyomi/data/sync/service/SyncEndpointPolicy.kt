package eu.kanade.tachiyomi.data.sync.service

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Keep credentials on the explicitly configured origin; never interpret folder names as URLs. */
internal object SyncEndpointPolicy {
    fun parseBase(value: String): HttpUrl {
        val base = requireNotNull(value.trim().toHttpUrlOrNull()) { "Invalid sync server URL" }
        require(
            base.username.isEmpty() && base.password.isEmpty() &&
                base.query == null && base.fragment == null,
        ) { "Sync server URL contains unsupported components" }
        return base
    }

    fun folderSegments(folder: String): List<String> =
        folder.split('/').filter { it.isNotEmpty() }.also { parts ->
            require(parts.none { it == "." || it == ".." || '\\' in it || it.any(Char::isISOControl) }) {
                "Invalid WebDAV folder"
            }
        }

    fun append(base: HttpUrl, segments: List<String>): HttpUrl =
        base.newBuilder().apply {
            segments.forEach { addPathSegment(it) }
        }.build()
}
