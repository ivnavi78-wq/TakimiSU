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
            httpCode in setOf(502, 503, 504) -> httpCode
            else -> null
        }

    val sourceWideAccessDenied: Boolean
        get() = challenge

    companion object {
        private val explicitStatus = Regex("""\bhttp(?:\s+error|\s+status(?:\s+code)?)?\s*[:=]?\s*(\d{3})\b""")
        private val bareStatus = Regex("""^[1-5]\d{2}$""")
        private val urlText = Regex("""https?://\S+""")
        private val explicitChallenge = Regex("""\b(?:cloudflare\s+(?:challenge|protection|blocked|bypass|error)|captcha\s+(?:required|failed|challenge)|(?:solve|complete|verify|blocked by)\s+(?:a\s+)?captcha|ddos\s+protection|just a moment)\b""")
        private val explicitRateLimit = Regex("""\b(?:too many requests|rate limit(?:ed| exceeded| reached)|rate-limit(?:ed| exceeded| reached))\b""")

        fun from(error: Throwable): SourceFailureSignal {
            val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
            val messages = causes.map { urlText.replace(it.message.orEmpty().trim().lowercase(), "") }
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
                    it.trim() in setOf("cloudflare", "captcha", "ddos", "just a moment") ||
                        explicitChallenge.containsMatchIn(it)
                }
            val deferred = causes.any { it is HostCooldownException || it is SourceRateLimiter.SourceCooldownException }
            val rateLimited = code == 429 || messages.any { it.trim() == "rate limit" || explicitRateLimit.containsMatchIn(it) }
            return SourceFailureSignal(code, auth, challenge, rateLimited, deferred)
        }
    }
}
