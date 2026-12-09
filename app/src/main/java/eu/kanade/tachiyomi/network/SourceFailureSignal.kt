package eu.kanade.tachiyomi.network

import eu.kanade.tachiyomi.network.interceptor.HostCooldownException

/** Extension exceptions may be untyped. Never infer a status from an arbitrary number in a message. */
internal data class SourceFailureSignal(
    val httpCode: Int?,
    val authentication: Boolean,
    val challenge: Boolean,
    val rateLimited: Boolean,
    val deferred: Boolean,
) {
    val stopImmediateRetry: Boolean
        get() = deferred || authentication || challenge || rateLimited || httpCode in setOf(401, 403, 404, 410, 429, 451)

    val protectionCode: Int?
        get() = when {
            deferred -> null
            rateLimited -> 429
            challenge -> 403
            httpCode in setOf(401, 403, 502, 503, 504) -> httpCode
            else -> null
        }

    val sourceWideAccessDenied: Boolean
        get() = challenge || (httpCode == 403 && !authentication)

    companion object {
        private val explicitStatus = Regex("""\bhttp(?:\s+error|\s+status(?:\s+code)?)?\s*[:=]?\s*(\d{3})\b""")
        private val bareStatus = Regex("""^[1-5]\d{2}$""")

        fun from(error: Throwable): SourceFailureSignal {
            val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
            val messages = causes.map { it.message.orEmpty().trim().lowercase() }
            val code = causes.filterIsInstance<HostCooldownException>().firstOrNull()?.httpCode
                ?: messages.firstNotNullOfOrNull { msg ->
                    (explicitStatus.find(msg)?.groupValues?.get(1) ?: bareStatus.matchEntire(msg)?.value)
                        ?.toIntOrNull()
                }
            val auth = code == 401 || messages.any {
                "авториз" in it || "authentication" in it || "unauthorized" in it ||
                    "login required" in it || "log in" in it || "sign in" in it ||
                    ("webview" in it && ("login" in it || "auth" in it || "авториз" in it))
            }
            val challenge = causes.any { it.javaClass.simpleName == "CloudflareBypassException" } ||
                messages.any {
                    "cloudflare" in it || "captcha" in it || "just a moment" in it ||
                        "ddos" in it
                }
            val deferred = causes.any { it is HostCooldownException || it is SourceRateLimiter.SourceCooldownException }
            val rateLimited = code == 429 || messages.any { "too many requests" in it || "rate limit" in it }
            return SourceFailureSignal(code, auth, challenge, rateLimited, deferred)
        }
    }
}
