package eu.kanade.tachiyomi.util

import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

class CrashCategoryTest {
    @Test
    fun `category ignores message and nested private data`() {
        val error = java.io.IOException("https://private.example/?token=SECRET", IllegalArgumentException("Private title"))
        assertEquals("io", crashCategory(error))
        assertEquals("other", crashCategory(RuntimeException("SECRET")))
    }

    @Test
    fun `serialized crash omits sensitive text and preserves category`() {
        val encoded = Json.encodeToString(GlobalExceptionHandler.ThrowableSerializer, IllegalStateException("SECRET /private/path"))
        assertFalse(encoded.contains("SECRET"))
        assertFalse(encoded.contains("/private/path"))
        val restored = Json.decodeFromString(GlobalExceptionHandler.ThrowableSerializer, encoded)
        assertEquals("state", crashCategory(restored))
    }

    @Test
    fun `unrecognized category is discarded`() {
        assertEquals("other", crashCategory(RecordedCrash("private.example")))
        assertEquals("memory", crashCategory(OutOfMemoryError()))
    }
}
