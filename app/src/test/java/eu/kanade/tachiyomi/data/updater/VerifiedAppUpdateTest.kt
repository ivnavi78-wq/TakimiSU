package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

// KMK -->
class VerifiedAppUpdateTest {

    @TempDir
    lateinit var cache: File

    @Test
    fun `scheduled work only posts a notification and cannot reuse its file for a different download`() = runBlocking {
        val ready = mutableListOf<File>()
        repeat(2) { attempt ->
            deliverAppUpdate(
                cache,
                scheduled = true,
                download = { it.writeText("apk-$attempt") },
                verify = { assertEquals("apk-$attempt", it.readText()) },
                notifyReady = { ready.add(it) },
                requestConfirmation = { error("Scheduled job tried to start an install session") },
            )
        }
        assertNotEquals(ready.first(), ready.last())
        assertFalse(ready.first().exists())
        assertEquals("apk-1", ready.last().readText())
    }

    @Test
    fun `manual work only hands off verified bytes and removes its copy`() = runBlocking {
        val steps = mutableListOf<String>()
        deliverAppUpdate(
            cache,
            scheduled = false,
            download = { it.writeText("apk") },
            verify = { steps.add("verify-" + it.readText()) },
            notifyReady = { error("Second install offered") },
            requestConfirmation = { steps.add("request-" + it.readText()) },
        )
        assertEquals(listOf("verify-apk", "request-apk"), steps)
        assertFalse(cache.walk().any { it.isFile })
    }

    @Test
    fun `invalid or cancelled downloads never reach either installer`() {
        for (scheduled in listOf(true, false)) {
            for (cause in listOf(SecurityException(), CancellationException())) {
                val thrown = assertThrows(Exception::class.java) {
                    runBlocking {
                        deliverAppUpdate(
                            cache,
                            scheduled,
                            download = { it.writeText("apk") },
                            verify = { throw cause },
                            notifyReady = { error("Offered invalid APK") },
                            requestConfirmation = { error("Tried to install invalid APK") },
                        )
                    }
                }
                assertEquals(cause, thrown)
                assertFalse(cache.walk().any { it.isFile })
            }
        }
    }

    @Test
    fun `blocked installation does not fall back to opening the APK`() {
        assertThrows(SecurityException::class.java) {
            runBlocking {
                deliverAppUpdate(
                    cache,
                    scheduled = false,
                    download = { it.writeText("apk") },
                    verify = {},
                    notifyReady = { error("Offered alternative after block") },
                    requestConfirmation = { throw SecurityException() },
                )
            }
        }
        assertFalse(cache.walk().any { it.isFile })
    }
}
// KMK <--
