package eu.kanade.tachiyomi.data.sync

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SyncRemovalPolicyTest {
    @Test
    fun `missing or invalid timestamp cannot remove a favorite`() {
        assertFalse(canApplyRemoteRemoval(10L, null))
        assertFalse(canApplyRemoteRemoval(null, 0L))
    }

    @Test
    fun `older or tied removal cannot overwrite local favorite`() {
        assertFalse(canApplyRemoteRemoval(20L, 10L))
        assertFalse(canApplyRemoteRemoval(20L, 20L))
    }

    @Test
    fun `explicit newer removal can be applied`() {
        assertTrue(canApplyRemoteRemoval(10L, 20L))
        assertTrue(canApplyRemoteRemoval(null, 20L))
    }
}
