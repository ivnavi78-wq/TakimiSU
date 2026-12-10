package eu.kanade.tachiyomi.data.library

import androidx.work.Data
import androidx.work.workDataOf
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.util.UUID

// KMK -->
class LibraryUpdateSelectionStoreTest {
    private val requestId = UUID.fromString("88076d7a-7ff7-4e18-ab4d-11e03b71d60a")

    @Test
    fun `1805 full width IDs round trip while WorkManager only carries the request reference`() {
        val ids = (1L..1805L).map { Long.MAX_VALUE - it }
        val payload = LibraryUpdateSelectionStore.encode(ids)
        assertTrue(payload.size > Data.MAX_DATA_BYTES)
        assertArrayEquals(ids.toLongArray(), LibraryUpdateSelectionStore.decode(payload))

        // Building this Data still enforces WorkManager's size limit.
        val input = workDataOf(LibraryUpdateSelectionStore.REQUEST_ID_KEY to requestId.toString())
        assertEquals(1, input.keyValueMap.size)
        assertNull(input.getLongArray(LibraryUpdateSelectionStore.LEGACY_IDS_KEY))
        assertEquals(
            ids.toSet(),
            LibraryUpdateSelectionStore.resolve(input, requestId) { id ->
                assertEquals(requestId, id)
                LibraryUpdateSelectionStore.decode(payload)
            },
        )
    }

    @Test
    fun `explicit empty selection remains distinct from global or category requests`() {
        val reference = workDataOf(LibraryUpdateSelectionStore.REQUEST_ID_KEY to requestId.toString())
        assertEquals(
            emptySet<Long>(),
            LibraryUpdateSelectionStore.resolve(reference, requestId) {
                LibraryUpdateSelectionStore.decode(LibraryUpdateSelectionStore.encode(emptyList()))
            },
        )
        val legacyEmpty = workDataOf(LibraryUpdateSelectionStore.LEGACY_IDS_KEY to longArrayOf())
        assertEquals(emptySet<Long>(), LibraryUpdateSelectionStore.resolve(legacyEmpty, requestId) { error("No file expected") })

        for (input in listOf(
            Data.EMPTY,
            workDataOf("category" to 42L),
            workDataOf(LibraryUpdateSelectionStore.LEGACY_IDS_KEY to null),
        )) {
            assertNull(LibraryUpdateSelectionStore.resolve(input, requestId) { error("No file expected") })
        }
    }

    @Test
    fun `pending legacy inline requests keep their complete selection`() {
        val input = workDataOf(LibraryUpdateSelectionStore.LEGACY_IDS_KEY to longArrayOf(11L, Long.MAX_VALUE, 11L))
        assertEquals(setOf(11L, Long.MAX_VALUE), LibraryUpdateSelectionStore.resolve(input, requestId) { error("No file expected") })
    }

    @Test
    fun `missing request payload fails without falling back to legacy IDs or the whole library`() {
        val input = workDataOf(
            LibraryUpdateSelectionStore.REQUEST_ID_KEY to requestId.toString(),
            LibraryUpdateSelectionStore.LEGACY_IDS_KEY to longArrayOf(11L),
        )
        val missing = FileNotFoundException("Fixture request unavailable")
        assertSame(
            missing,
            assertThrows(FileNotFoundException::class.java) {
                LibraryUpdateSelectionStore.resolve(input, requestId) { throw missing }
            },
        )
    }

    @Test
    fun `invalid request reference never loads a different work request or becomes global`() {
        for (reference in listOf(null, "", "../request", UUID.randomUUID().toString(), requestId.toString().uppercase(), 42L)) {
            val input = workDataOf(LibraryUpdateSelectionStore.REQUEST_ID_KEY to reference)
            assertThrows(IllegalArgumentException::class.java) {
                LibraryUpdateSelectionStore.resolve(input, requestId) { error("Invalid reference must not be read") }
            }
        }
        assertThrows(IllegalArgumentException::class.java) {
            LibraryUpdateSelectionStore.resolve(
                workDataOf(LibraryUpdateSelectionStore.LEGACY_IDS_KEY to "invalid"),
                requestId,
            ) { error("No file expected") }
        }
    }

    @Test
    fun `truncated malformed and inconsistent payloads fail before producing a selection`() {
        val valid = LibraryUpdateSelectionStore.encode(listOf(11L, 22L))
        val corrupt = listOf(
            byteArrayOf(),
            valid.copyOf(11),
            valid.copyOf(valid.size - 1),
            valid + byteArrayOf(0),
            ByteBuffer.wrap(valid.copyOf()).putInt(0, 0).array(),
            ByteBuffer.wrap(valid.copyOf()).putInt(4, 2).array(),
            ByteBuffer.wrap(valid.copyOf()).putInt(8, -1).array(),
            ByteBuffer.wrap(valid.copyOf()).putInt(8, Int.MAX_VALUE).array(),
            ByteBuffer.wrap(valid.copyOf()).putLong(12, 0L).array(),
            ByteBuffer.wrap(valid.copyOf()).putLong(12, -1L).array(),
            ByteBuffer.wrap(valid.copyOf()).putLong(20, 11L).array(),
        )
        val input = workDataOf(LibraryUpdateSelectionStore.REQUEST_ID_KEY to requestId.toString())
        for (payload in corrupt) {
            assertThrows(IllegalArgumentException::class.java) {
                LibraryUpdateSelectionStore.resolve(input, requestId) { LibraryUpdateSelectionStore.decode(payload) }
            }
        }
    }

    @Test
    fun `encoding keeps selection order and removes duplicates but rejects invalid database IDs`() {
        assertArrayEquals(
            longArrayOf(22L, 11L, Long.MAX_VALUE),
            LibraryUpdateSelectionStore.decode(LibraryUpdateSelectionStore.encode(listOf(22L, 11L, 22L, Long.MAX_VALUE))),
        )
        for (id in listOf(0L, -1L)) {
            assertThrows(IllegalArgumentException::class.java) { LibraryUpdateSelectionStore.encode(listOf(id)) }
        }
    }
}
// KMK <--
