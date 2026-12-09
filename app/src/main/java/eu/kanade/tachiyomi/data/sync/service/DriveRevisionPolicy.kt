package eu.kanade.tachiyomi.data.sync.service

internal data class DriveRevision(val id: String, val version: Long) {
    init {
        require(id.isNotBlank() && version > 0) { "Invalid remote revision" }
    }
}

internal object DriveRevisionPolicy {
    fun single(revisions: List<DriveRevision>): DriveRevision? {
        check(revisions.size <= 1) { "Multiple remote sync files; manual reconciliation required" }
        return revisions.singleOrNull()
    }

    fun requireUnchanged(expected: DriveRevision?, actual: DriveRevision?) {
        check(expected == actual) { "Remote sync file changed; retry after reconciliation" }
    }

    fun recordNextPageToken(seen: MutableSet<String>, token: String?) {
        if (!token.isNullOrEmpty()) {
            check(seen.add(token)) { "Remote sync listing repeated a page token" }
        }
    }

    fun singleStrongEtag(values: List<String>): String? =
        values.singleOrNull()?.takeIf(::isStrongEtag)

    fun requireWriteValidator(etag: String?): String =
        checkNotNull(etag?.takeIf(::isStrongEtag)) { "Missing strong remote write validator; refusing replacement" }

    fun isStrongEtag(value: String): Boolean =
        value.length >= 2 && value.first() == '"' && value.last() == '"' &&
            value.substring(1, value.lastIndex).all { it == '!' || it in '#'..'~' || it.code in 128..255 }
}
