package eu.kanade.tachiyomi.data

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AutomaticWorkPolicyTest {
    @Test
    fun `recent attempts suppress only the immediate scheduled duplicate`() {
        assertTrue(AutomaticWorkPolicy.recentAttempt(1_000L, 1_000L))
        assertTrue(AutomaticWorkPolicy.recentAttempt(1_000L, 600_999L))
        assertFalse(AutomaticWorkPolicy.recentAttempt(1_000L, 601_000L))
        assertFalse(AutomaticWorkPolicy.recentAttempt(0L, 1_000L))
        assertFalse(AutomaticWorkPolicy.recentAttempt(2_000L, 1_000L))
    }
}
