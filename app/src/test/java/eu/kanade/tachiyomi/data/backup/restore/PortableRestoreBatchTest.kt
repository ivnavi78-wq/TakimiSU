package eu.kanade.tachiyomi.data.backup.restore

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CancellationException

// KMK -->
class PortableRestoreBatchTest {
    @Test
    fun successiveChangesToOneStoreUnwindInReverseOrder() {
        val batch = PortableRestoreBatch()
        var value = 1
        val trace = mutableListOf<Int>()
        fun restore(old: Int): Boolean {
            trace.add(old)
            value = old
            return true
        }
        batch.change(this, { value }, ::restore) { value = 2 }
        batch.change(this, { value }, ::restore) { value = 3 }
        assertTrue(batch.rollback())
        assertEquals(1, value)
        assertEquals(listOf(2, 1), trace)
    }

    @Test
    fun cancellationAfterPublicationStillRegistersRollback() {
        val batch = PortableRestoreBatch()
        var value = "local"
        assertThrows(CancellationException::class.java) {
            batch.change(this, { value }, { old ->
                value = old
                true
            }) {
                value = "import"
                throw CancellationException()
            }
        }
        assertTrue(batch.rollback())
        assertEquals("local", value)
    }

    @Test
    fun unrelatedUndoContinuesPastWriteFailureAndNewerEdit() {
        val batch = PortableRestoreBatch()
        var value = "local"
        var calls = 0
        batch.onRollback {
            calls++
            true
        }
        batch.change(this, { value }, { old ->
            value = old
            true
        }) { value = "import" }
        batch.onRollback { error("disk unavailable") }
        value = "newer"
        assertFalse(batch.rollback())
        assertEquals("newer", value)
        assertEquals(1, calls)
        assertTrue(batch.rollback())
        assertEquals(1, calls)
    }

    @Test
    fun completedBatchDiscardsUndo() {
        val batch = PortableRestoreBatch()
        var value = "local"
        batch.change(this, { value }, { old ->
            value = old
            true
        }) { value = "import" }
        batch.finish()
        assertTrue(batch.rollback())
        assertEquals("import", value)
    }
}
// KMK <--
