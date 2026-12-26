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

    // A generic login instruction is attached to *any* failed request by some extensions.
    // It still disallows unattended repair but cannot establish why this resource returned 404.
    val notFoundWithLoginHint: Boolean
        get() = httpCode == 404 && authentication && !challenge && !rateLimited && !deferred

    val authenticationReason: String?
        get() = if (!authentication) {
            null
        } else {
            when (httpCode) {
                401 -> "http_401"
                403 -> "http_403"
                404 -> "http_404"
                else -> "extension_message"
            }
        }

    // KMK --> The journal stores a single message. Never copy private text from nested causes.
    fun journalMessage(outer: String?, loginLabel: () -> String): String? {
        if (!authentication) return outer
        if (httpCode != 401 && requestsLogin(outer.orEmpty())) return outer
        if (httpCode == 401 && explicitStatus.find(clean(outer))?.groupValues?.get(1) == "401") return outer
        val label = loginLabel()
        return if (httpCode == null) label else "HTTP $httpCode · $label"
    }
    // KMK <--

    val sourceWideAccessDenied: Boolean
        get() = challenge

    companion object {
        private val explicitStatus = Regex("""\bhttp(?:\s+error|\s+status(?:\s+code)?)?\s*[:=]?\s*(\d{3})\b""")
        private val bareStatus = Regex("""^[1-5]\d{2}$""")
        private val authRequirement = Regex("""\b(?:authentication (?:required|failed|needed)|authorization (?:required|failed|needed)|unauthorized|login (?:required|failed|needed)|(?:please|must|need to) (?:log in|sign in|login)|not (?:logged|signed) in)\b""")
        private val russianAuthRequirement = Regex("""(?:необходим[ао]?|требуется|нужна|пройдите|выполните|ошибка)\s+(?:повторная\s+)?авторизац|авторизац\w*\s+(?:необходима|требуется|не выполнена|не удалась)|(?:войдите|авторизуйтесь)|(?:требуется|необходим)\s+вход""")
        private val urlText = Regex("""https?://\S+""")
        private val explicitChallenge = Regex("""\b(?:cloudflare\s+(?:challenge|protection|blocked|bypass|error)|captcha\s+(?:required|failed|challenge)|(?:solve|complete|verify|blocked by)\s+(?:a\s+)?captcha|ddos\s+protection|just a moment)\b""")
        private val explicitRateLimit = Regex("""\b(?:too many requests|rate limit(?:ed| exceeded| reached)|rate-limit(?:ed| exceeded| reached))\b""")

        // KMK --> Export only stable categories, never exception messages or extension identifiers.
        fun indicatesObsoleteUrl(message: String): Boolean {
            val text = urlText.replace(message.lowercase(), "")
            return "url серии изменился" in text || "старого api" in text || "old api/url" in text || "перенесите/мигрируйте" in text ||
                "manga not found" in text || "series not found" in text || "title not found" in text
        }

        // OkHttp's whole-call timeout is an InterruptedIOException, unlike a socket read timeout.
        fun isTimeout(error: Throwable): Boolean = generateSequence(error) { it.cause }.take(8).any {
            it is java.net.SocketTimeoutException ||
                (it is java.io.InterruptedIOException && it.message.equals("timeout", ignoreCase = true))
        }

        fun failureKind(error: Exception): String {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
            return when {
                isTimeout(error) -> "timeout"
                causes.any { it is java.net.UnknownHostException } -> "dns"
                causes.any { it is javax.net.ssl.SSLException } -> "tls"
                causes.any { it is java.net.ConnectException || it is java.net.SocketException } -> "connection"
                causes.any {
                    it is kotlinx.serialization.SerializationException || it is org.json.JSONException ||
                        it is java.text.ParseException || it is NumberFormatException
                } -> "parse"
                causes.any { it is NoSuchElementException || it is IndexOutOfBoundsException } -> "missing_element"
                causes.any { indicatesObsoleteUrl(it.message.orEmpty()) } -> "url_changed"
                causes.any { it is java.io.IOException } -> "io"
                causes.any { it is IllegalArgumentException } -> "invalid_argument"
                causes.any { it is IllegalStateException } -> "invalid_state"
                else -> "other"
            }
        }
        // KMK <--

        // KMK --> The worker and Radar must agree on login prompts that arrive with a 404.
        fun requestsLogin(message: String): Boolean = matchesLoginPrompt(urlText.replace(message.trim().lowercase(), ""))

        private fun matchesLoginPrompt(text: String): Boolean =
            authRequirement.containsMatchIn(text) || russianAuthRequirement.containsMatchIn(text) ||
                text.trim() in setOf("authentication", "authorization", "login required", "авторизация")
        // KMK <--

        fun from(error: Throwable): SourceFailureSignal {
            val causes = generateSequence(error) { it.cause?.takeUnless { cause -> cause === it } }.take(8).toList()
            return classify(causes.map { clean(it.message) }, causes)
        }

        // KMK --> Reuse live detection when only the saved, single-line journal message survives.
        private fun clean(raw: String?) = urlText.replace(raw.orEmpty().trim().lowercase(), "").trim()

        fun journalReason(raw: String?): String {
            if (raw == null) return "missing_message"
            val message = clean(raw)
            return classify(listOf(message), emptyList()).detail(listOf(message)) ?: "unclassified"
        }

        fun remoteReason(error: Exception): String {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
            if (causes.any { it is java.net.SocketTimeoutException }) return "socket_timeout"
            if (isTimeout(error)) return "call_timeout"
            val messages = causes.map { clean(it.message) }
            return classify(messages, causes).detail(messages) ?: when (val kind = failureKind(error)) {
                "other" -> when (error.javaClass) {
                    Exception::class.java -> "plain_exception"
                    RuntimeException::class.java -> "runtime_exception"
                    else -> "unclassified"
                }
                else -> kind
            }
        }

        private fun SourceFailureSignal.detail(messages: List<String>): String? = when {
            deferred -> "deferred"
            rateLimited -> "rate_limit"
            authentication && httpCode == 404 -> "http_404_login_hint"
            authentication -> authenticationReason
            challenge -> "challenge"
            httpCode in 400..599 -> "http_$httpCode"
            messages.any { "старого api" in it || "old api/url" in it } -> "legacy_api"
            messages.any { "лицензировано" in it && "нет глав" in it } -> "licensed_empty"
            messages.any { it == "нет глав" || it == "no chapters found" } -> "empty_chapters"
            messages.any { it == "источник не найден" || it == "source not found" } -> "missing_source"
            messages.any(::indicatesObsoleteUrl) -> "url_changed"
            messages.any { "таймаут запроса источника" in it || "timed out" in it || it == "timeout" } -> "timeout"
            else -> null
        }

        private fun classify(messages: List<String>, causes: List<Throwable>): SourceFailureSignal {
            // KMK <--
            // KMK --> A wrapper may advertise a missing page even when the cause explicitly requires login.
            val codes = messages.mapNotNull { msg ->
                (explicitStatus.find(msg)?.groupValues?.get(1) ?: bareStatus.matchEntire(msg)?.value)?.toIntOrNull()
            }
            val code = causes.filterIsInstance<HostCooldownException>().firstOrNull()?.httpCode
                ?: when {
                    429 in codes -> 429
                    codes.firstOrNull() == 404 && 401 in codes -> 401
                    else -> codes.firstOrNull()
                }
            val auth = code == 401 || ((code == null || code == 403 || code == 404) && messages.any(::matchesLoginPrompt))
            // KMK <--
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
