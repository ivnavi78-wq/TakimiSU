package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest

// KMK -->
/** The selected GitHub asset travels intact through the notification, retry and worker. */
internal class PublishedUpdate private constructor(
    val tag: String,
    val url: String,
    val digest: String,
    private val versionCode: Long?,
) {
    val title = "$tag · ${url.substringAfterLast('/')}"
    val receipt = "$title\nSHA-256 ${digest.substringAfter(':')}"

    fun matchesVersion(candidateVersion: Long): Boolean = versionCode == null || versionCode == candidateVersion

    /** No extra file pass for manual installs. An unmatched session is abandoned by the caller. */
    suspend fun verify(file: File, destination: OutputStream? = null) {
        val hash = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        val context = currentCoroutineContext()
        file.inputStream().use { input ->
            while (true) {
                context.ensureActive()
                val count = input.read(buffer)
                if (count == -1) break
                hash.update(buffer, 0, count)
                destination?.write(buffer, 0, count)
            }
        }
        context.ensureActive()
        if (hash.digest().toHexString() != digest.substringAfter(':')) throw UpdateDigestMismatch()
    }

    companion object {
        private val SHA256 = Regex("""sha256:[0-9a-fA-F]{64}""")
        private val TAG = Regex("""[A-Za-z0-9][A-Za-z0-9._+-]{0,95}""")
        private val APK = Regex("""[A-Za-z0-9][A-Za-z0-9._+-]{0,180}\.apk""")
        private val DEV_APK = Regex("""TakimiSU-dev-(arm64-v8a|armeabi-v7a|x86_64|x86|universal)\.apk""")

        fun parse(
            repository: String,
            tag: String?,
            url: String?,
            digest: String?,
            devChannel: Boolean,
        ): PublishedUpdate? {
            if (digest == null || !SHA256.matches(digest)) return null
            if (tag == null || !TAG.matches(tag) || url == null) return null
            val name = url.substringAfterLast('/')
            if (!APK.matches(name) || url != "https://github.com/$repository/releases/download/$tag/$name") return null
            val dev = tag.startsWith("takimi-dev-")
            if (dev != devChannel) return null
            val code = if (dev) {
                if (!DEV_APK.matches(name)) return null
                val value = tag.substringAfter("takimi-dev-").toIntOrNull() ?: return null
                if (value <= 0 || tag != "takimi-dev-$value") return null
                value.toLong()
            } else {
                null
            }
            return PublishedUpdate(tag, url, digest.lowercase(), code)
        }
    }
}

internal class UpdateDigestMismatch : SecurityException()
// KMK <--
