package eu.kanade.tachiyomi.ui.manga

internal object RadarCachePolicy {
    fun isFresh(checkedAt: Long, now: Long, maxAge: Long): Boolean =
        checkedAt >= 0L && now >= checkedAt && maxAge >= 0L && now - checkedAt <= maxAge

    fun canCacheNegative(checked: Int, expected: Int, failed: Int, deferred: Int): Boolean =
        expected > 0 && checked == expected && failed == 0 && deferred == 0
}
