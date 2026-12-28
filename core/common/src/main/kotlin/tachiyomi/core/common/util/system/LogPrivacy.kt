package tachiyomi.core.common.util.system

import logcat.LogPriority
import logcat.LogcatLogger
import java.io.IOException
import java.util.concurrent.CancellationException

// KMK -->
/** Logs are for operational events. Never try to reconstruct the safe part of a request or payload. */
object LogPrivacy {
    const val OMITTED = "[private data omitted]"

    private val tagPattern = Regex("[A-Za-z][A-Za-z0-9_.$-]{0,79}")
    private val secrets = Regex(
        """authorization|bearer|cookie|password|passwd|passphrase|credential|token|oauth|session[_-]?id|api[_-]?key|""" +
            """private[_-]?key|client[_-]?secret|signature|android[_-]?id|device[_-]?id|account[_-]?id|""" +
            """\bbasic\s+[a-z0-9+/]{6}|\bcode\s*[:=]|\bstate\s*[:=]|\b[a-z0-9_-]{32,}\b""",
        RegexOption.IGNORE_CASE,
    )
    private val parameter = Regex("""[A-Za-z0-9_.-]+\s*=\s*(?!-?\d+(?:\.\d+)?(?:ms|s)?\b|true\b|false\b)\S""")
    private val summary = Regex(
        """HTTP (?:status=[1-5]\d\d|failure=(?:cancelled|timeout|dns|tls|io)) elapsedMs=\d{1,16}""" +
            """(?: protocol=(?:http/1\.[01]|h2|h2_prior_knowledge|spdy/3\.1|quic|h3) tls=(?:true|false))?""",
    )

    fun tag(input: String): String =
        if (input.length <= 80 && tagPattern.matches(input) && !secrets.containsMatchIn(input)) input else "TakimiSU"

    fun message(input: String): String {
        if (input.length > 384) return OMITTED
        if (input.startsWith("HTTP ") && summary.matches(input)) return input
        // Reject the entire record, including continuations, before any printer splits it into lines.
        if (input.any { it < ' ' || it in "/\\?#@%{}&" } || secrets.containsMatchIn(input) || parameter.containsMatchIn(input)) {
            return OMITTED
        }
        return input
    }

    /** Even a nested exception message can contain request headers or a complete OAuth redirect. */
    fun failure(error: Throwable): String = when (error) {
        is CancellationException -> "cancelled"
        is java.net.SocketTimeoutException -> "timeout"
        is java.net.UnknownHostException -> "dns"
        is javax.net.ssl.SSLException -> "tls"
        is IOException -> "io"
        is SecurityException -> "security"
        is IllegalArgumentException -> "argument"
        is IllegalStateException -> "state"
        is OutOfMemoryError -> "memory"
        else -> "other"
    }
}

class PrivacyLogcatLogger(private val target: LogcatLogger) : LogcatLogger by target {
    override fun log(priority: LogPriority, tag: String, message: String) {
        target.log(priority, LogPrivacy.tag(tag), LogPrivacy.message(message))
    }
}
// KMK <--
