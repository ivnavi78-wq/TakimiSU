package eu.kanade.tachiyomi.data.sync.service

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DriveAuthorizationAttemptsTest {
    @Test
    fun `PKCE challenge matches RFC 7636 example`() {
        val attempt = DriveAuthorizationAttempts.Attempt(
            "fixture-state",
            "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk",
            "",
            0,
        )
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", attempt.challenge)
    }

    @Test
    fun `missing mismatched and replayed states cannot claim an attempt`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val attempt = attempts.begin("fixture")
        assertTrue(attempt.state.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertTrue(attempt.verifier.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(attempt.state, attempt.verifier)
        assertNull(attempts.consume(null))
        assertNull(attempts.consume("incorrect"))
        assertFalse(attempts.complete(attempt) { error("unclaimed") })
        assertSame(attempt, attempts.consume(attempt.state))
        assertNull(attempts.consume(attempt.state))
        var committed = 0
        assertTrue(attempts.complete(attempt) { committed++ })
        assertFalse(attempts.complete(attempt) { committed++ })
        assertEquals(1, committed)
    }

    @Test
    fun `expired attempts cannot claim or commit even after exchange starts`() {
        var now = 0L
        val attempts = DriveAuthorizationAttempts({ now })
        val first = attempts.begin("")
        now = 600_001L
        assertNull(attempts.consume(first.state))
        val second = attempts.begin("")
        assertSame(second, attempts.consume(second.state))
        now += 600_001L
        assertFalse(attempts.complete(second) { error("expired") })
    }

    @Test
    fun `new sign in supersedes pending callback and in flight token exchange`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val first = attempts.begin("old")
        assertSame(first, attempts.consume(first.state))
        val second = attempts.begin("current")
        assertNull(attempts.consume(first.state))
        assertFalse(attempts.complete(first) { error("superseded") })
        attempts.discard(first)
        assertSame(second, attempts.consume(second.state))
        assertEquals("current", second.previousRefreshToken)
        assertTrue(attempts.complete(second) {})
    }

    @Test
    fun `connection invalidation cancels an unclaimed browser attempt`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val epoch = attempts.connectionEpoch()
        val attempt = attempts.begin("fixture")
        assertEquals(epoch, attempts.connectionEpoch())
        attempts.invalidate()
        assertNotEquals(epoch, attempts.connectionEpoch())
        assertNull(attempts.consume(attempt.state))
        assertFalse(attempts.complete(attempt) { error("invalidated") })
    }

    @Test
    fun `switching away and back cannot revive an in flight exchange`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val originalEpoch = attempts.connectionEpoch()
        val attempt = attempts.begin("fixture")
        assertSame(attempt, attempts.consume(attempt.state))
        attempts.invalidate()
        attempts.invalidate()
        assertNotEquals(originalEpoch, attempts.connectionEpoch())
        assertFalse(attempts.complete(attempt) { error("stale exchange") })
        val current = attempts.begin("fixture")
        attempts.discard(attempt)
        assertSame(current, attempts.consume(current.state))
        assertTrue(attempts.complete(current) {})
    }

    // KMK -->
    @Test
    fun `restored settings invalidate browser results even if service and token match`() {
        var revision = "original"
        val attempts = DriveAuthorizationAttempts({ 0 }, requestRevision = { revision })
        val pending = attempts.begin("unchanged")
        revision = "settings-restored"
        assertNull(attempts.consume(pending.state))
        val claimed = attempts.begin("unchanged")
        assertSame(claimed, attempts.consume(claimed.state))
        assertTrue(attempts.awaitingExchange(claimed))
        revision = "settings-restored-again"
        assertFalse(attempts.awaitingExchange(claimed))
        assertFalse(attempts.complete(claimed) { error("stale exchange") })
        val current = attempts.begin("unchanged")
        assertSame(current, attempts.consume(current.state))
        assertTrue(attempts.complete(current) {})
    }

    @Test
    fun `rotation keeps the account but supersedes an in flight grant using old credentials`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val originalEpoch = attempts.connectionEpoch()
        val attempt = attempts.begin("previous")
        assertSame(attempt, attempts.consume(attempt.state))
        attempts.discardPendingGrant()
        assertEquals(originalEpoch, attempts.connectionEpoch())
        assertFalse(attempts.complete(attempt) { error("stale grant") })
        val next = attempts.begin("rotated")
        assertSame(next, attempts.consume(next.state))
        assertTrue(attempts.complete(next) { attempts.invalidate() })
        assertNotEquals(originalEpoch, attempts.connectionEpoch())
    }
    // KMK <--

    @Test
    fun `discarded attempt cannot be replayed`() {
        val attempts = DriveAuthorizationAttempts({ 0 })
        val attempt = attempts.begin("")
        assertSame(attempt, attempts.consume(attempt.state))
        attempts.discard(attempt)
        assertNull(attempts.consume(attempt.state))
        assertFalse(attempts.complete(attempt) { error("discarded") })
    }
}
