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
        val code = httpStatus.find(msg)?.groupValues?.get(1)?.toIntOrNull()
            ?: bareStatus.matchEntire(msg)?.value?.toIntOrNull()
        return when {
            code == 451 -> Kind.ACCESS_RESTRICTED
            // KMK -->
            eu.kanade.tachiyomi.network.SourceFailureSignal.requestsLogin(msg) -> Kind.AUTH_REQUIRED
            // KMK <--
            "авториз" in msg || "login" in msg || "webview" in msg ||
                "authentication" in msg || "unauthorized" in msg ||
                code == 401 || code == 403 -> Kind.AUTH_REQUIRED
            "нет глав" in msg || "no chapters" in msg -> Kind.EMPTY_CHAPTERS
            "источник не найден" in msg || "source not found" in msg ||
                "source not installed" in msg -> Kind.MISSING_SOURCE
            code == 429 || (code != null && code in 500..599) ||
                "cloudflare" in msg || "captcha" in msg ||
                "cooldown" in msg || "cooling down" in msg ||
                "too many requests" in msg || "rate limit" in msg ||
                "timeout" in msg || "timed out" in msg || "таймаут" in msg ||
                "unable to resolve host" in msg || "failed to connect" in msg ||
                "connection reset" in msg || "connection refused" in msg ||
                "connection closed" in msg || "предохранителем" in msg -> Kind.TEMPORARY_NETWORK
            code == 404 || code == 410 ||
                "url серии изменился" in msg || "старого api" in msg ||
                "перенесите/мигрируйте" in msg || "manga not found" in msg ||
                "series not found" in msg || "title not found" in msg -> Kind.URL_CHANGED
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
