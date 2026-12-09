package eu.kanade.domain.sync

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.KeyGenerator

class DriveTokenCipherTest {
    private fun key() = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun `token pair round trips with randomized authenticated ciphertext`() {
        val key = key()
        val tokens = DriveTokens("fixture-access", "fixture-refresh")
        val first = DriveTokenCipher.encrypt(key, tokens)
        val second = DriveTokenCipher.encrypt(key, tokens)
        assertNotEquals(first, second)
        assertFalse(first.contains(tokens.access))
        assertFalse(first.contains(tokens.refresh))
        val restored = DriveTokenCipher.decrypt(key, first)
        assertEquals(tokens.access, restored.access)
        assertEquals(tokens.refresh, restored.refresh)
    }

    @Test
    fun `wrong key and modified ciphertext fail closed`() {
        val key = key()
        val value = DriveTokenCipher.encrypt(key, DriveTokens("fixture-access", "fixture-refresh"))
        assertThrows(Exception::class.java) { DriveTokenCipher.decrypt(key(), value) }
        val bytes = Base64.getDecoder().decode(value.removePrefix("v1:"))
        bytes[bytes.lastIndex] = (bytes.last().toInt() xor 1).toByte()
        assertThrows(Exception::class.java) {
            DriveTokenCipher.decrypt(key, "v1:" + Base64.getEncoder().encodeToString(bytes))
        }
    }

    @Test
    fun `portable secret ciphertext is bound to its purpose`() {
        val key = key()
        val value = SyncCredentialCipher.seal(key, "fixture-secret".toByteArray(), "fixture-api")
        assertEquals("fixture-secret", SyncCredentialCipher.open(key, value, "fixture-api").toString(Charsets.UTF_8))
        assertThrows(Exception::class.java) { SyncCredentialCipher.open(key, value, "fixture-dav") }
    }

    @Test
    fun `unknown format and truncated ciphertext fail closed`() {
        val key = key()
        assertThrows(Exception::class.java) { DriveTokenCipher.decrypt(key, "v2:invalid") }
        assertThrows(Exception::class.java) { DriveTokenCipher.decrypt(key, "v1:AA==") }
    }
}
