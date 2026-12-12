package eu.kanade.tachiyomi.ui.manga

/** Classification is evidence for repair eligibility, not proof of source death. */
internal object RadarErrorPolicy {
    enum class Kind {
        ACCESS_RESTRICTED,
        AUTH_REQUIRED,
        EMPTY_CHAPTERS,
        MISSING_SOURCE,
        URL_CHANGED,
        TEMPORARY_NETWORK,
        UNKNOWN,
    }

    private val httpStatus = Regex("""\bhttp(?:\s+error|\s+status(?:\s+code)?)?\s*[:=]?\s*(\d{3})\b""")
    private val bareStatus = Regex("""^\d{3}$""")

    fun classify(message: String): Kind {
        val msg = message.trim().lowercase()
        // KMK -->
        val codes = buildSet {
            bareStatus.matchEntire(msg)?.value?.toIntOrNull()?.let(::add)
            httpStatus.findAll(msg).mapNotNullTo(this) { it.groupValues[1].toIntOrNull() }
        }
        return when {
            451 in codes -> Kind.ACCESS_RESTRICTED
            // KMK <--
            // KMK -->
            eu.kanade.tachiyomi.network.SourceFailureSignal.requestsLogin(msg) -> Kind.AUTH_REQUIRED
            // KMK <--
            "авториз" in msg || "login" in msg || "webview" in msg ||
                "authentication" in msg || "unauthorized" in msg ||
                401 in codes || 403 in codes -> Kind.AUTH_REQUIRED
            codes.any { it == 429 || it in 500..599 } ||
                "cloudflare" in msg || "captcha" in msg ||
                "cooldown" in msg || "cooling down" in msg ||
                "too many requests" in msg || "rate limit" in msg ||
                "timeout" in msg || "timed out" in msg || "таймаут" in msg ||
                "unable to resolve host" in msg || "failed to connect" in msg ||
                "connection reset" in msg || "connection refused" in msg ||
                "connection closed" in msg || "предохранителем" in msg -> Kind.TEMPORARY_NETWORK
            "нет глав" in msg || "no chapters" in msg -> Kind.EMPTY_CHAPTERS
            "источник не найден" in msg || "source not found" in msg ||
                "source not installed" in msg -> Kind.MISSING_SOURCE
            // KMK -->
            404 in codes || 410 in codes || eu.kanade.tachiyomi.network.SourceFailureSignal.indicatesObsoleteUrl(msg) -> Kind.URL_CHANGED
            // KMK <--
            else -> Kind.UNKNOWN
        }
    }

    // KMK -->
    fun repairCategory(message: String): RadarErrorCategory = repairCategory(classify(message))

    fun repairCategory(kind: Kind): RadarErrorCategory = when (kind) {
        Kind.URL_CHANGED -> RadarErrorCategory.URL_OR_404
        Kind.MISSING_SOURCE -> RadarErrorCategory.DEAD_OR_MISSING_SOURCE
        else -> RadarErrorCategory.TEMPORARY_OR_AUTH
    }
    // KMK <--
}
