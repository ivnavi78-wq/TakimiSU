package eu.kanade.tachiyomi.data.sync.service

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/** Process-local, single-use OAuth attempt. Never persist or log the verifier or state. */
internal class DriveAuthorizationAttempts(
    private val elapsedMillis: () -> Long,
    private val random: SecureRandom = SecureRandom(),
    // KMK --> A restore may change the selected account without going through the settings screen.
    private val requestRevision: () -> String = { "" },
    // KMK <--
) {
    internal class Attempt(
        val state: String,
        val verifier: String,
        val previousRefreshToken: String,
        val startedAt: Long,
        // KMK -->
        val revision: String = "",
        // KMK <--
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
        // KMK -->
        Attempt(randomValue(), randomValue(), previousRefreshToken, elapsedMillis(), requestRevision()).also {
            // KMK <--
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

    // KMK -->
    @Synchronized
    fun awaitingExchange(attempt: Attempt): Boolean = active === attempt && consumed && isFresh(attempt)
    // KMK <--

    @Synchronized
    fun complete(attempt: Attempt, commit: () -> Unit): Boolean {
        // KMK -->
        if (!awaitingExchange(attempt)) return false
        // KMK <--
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
        // KMK -->
        elapsedMillis() - attempt.startedAt in 0L..600_000L && requestRevision() == attempt.revision
    // KMK <--

    private fun randomValue(): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also(random::nextBytes))
}
