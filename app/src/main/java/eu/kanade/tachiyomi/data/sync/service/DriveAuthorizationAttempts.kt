package eu.kanade.tachiyomi.data.sync.service

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Process-local, single-use OAuth attempt. Never persist or log the verifier or state. */
internal class DriveAuthorizationAttempts(
    private val elapsedMillis: () -> Long,
    private val random: SecureRandom = SecureRandom(),
) {
    internal class Attempt(
        val state: String,
        val verifier: String,
        val previousRefreshToken: String,
        val startedAt: Long,
    ) {
        val challenge: String
            get() = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
    }

    private var active: Attempt? = null
    private var consumed = false
    private var connectionEpoch = 0L

    @Synchronized
    fun begin(previousRefreshToken: String): Attempt =
        Attempt(randomValue(), randomValue(), previousRefreshToken, elapsedMillis()).also {
            active = it
            consumed = false
        }

    @Synchronized
    fun consume(state: String?): Attempt? {
        val attempt = active ?: return null
        if (!isFresh(attempt)) {
            active = null
            return null
        }
        if (consumed || state == null || !MessageDigest.isEqual(
                attempt.state.toByteArray(Charsets.UTF_8),
                state.toByteArray(Charsets.UTF_8),
            )
        ) {
            return null
        }
        consumed = true
        return attempt
    }

    @Synchronized
    fun complete(attempt: Attempt, commit: () -> Unit): Boolean {
        if (active !== attempt || !consumed || !isFresh(attempt)) return false
        active = null
        commit()
        return true
    }

    @Synchronized
    fun discard(attempt: Attempt) {
        if (active === attempt) active = null
    }

    // KMK -->
    /** A rotated token supersedes browser attempts bound to the old credential, but keeps the same account. */
    @Synchronized
    fun discardPendingGrant() {
        active = null
        consumed = false
    }

    /** Changing the selected service invalidates even an exchange already in flight. */
    @Synchronized
    fun invalidate() {
        discardPendingGrant()
        connectionEpoch++
    }
    // KMK <--

    @Synchronized
    fun connectionEpoch(): Long = connectionEpoch

    private fun isFresh(attempt: Attempt): Boolean =
        elapsedMillis() - attempt.startedAt in 0L..600_000L

    private fun randomValue(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
}
