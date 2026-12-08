package eu.kanade.tachiyomi.network

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BackgroundAuthBackoffTest {
    @Test
    fun `three recent failures pause background work without extending active pause`() {
        val policy = BackgroundAuthBackoff()
        policy.failure(1000)
        policy.failure(2000)
        assertEquals(0L, policy.remaining(2000))
        policy.failure(3000)
        assertEquals(120000L, policy.remaining(3000))
        policy.failure(4000)
        policy.success(4000)
        assertEquals(119000L, policy.remaining(4000))
        assertEquals(0L, policy.remaining(123000))
    }

    @Test
    fun `separated failures and successful requests do not trip the gate`() {
        val policy = BackgroundAuthBackoff()
        policy.failure(1000)
        policy.failure(62000)
        policy.failure(63000)
        assertEquals(0L, policy.remaining(63000))
        policy.success(64000)
        policy.failure(65000)
        policy.failure(66000)
        assertEquals(0L, policy.remaining(66000))
    }
}
