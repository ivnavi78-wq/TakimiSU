package eu.kanade.tachiyomi.data.updater

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

// KMK -->
class PublishedUpdateTest {
    @TempDir
    lateinit var cache: File

    private val repo = "ivnavi78-wq/TakimiSU"
    private val tag = "takimi-dev-209"
    private val name = "TakimiSU-dev-arm64-v8a.apk"
    private val url = "https://github.com/$repo/releases/download/$tag/$name"
    private val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    private fun update(
        link: String = url,
        release: String? = tag,
        digest: String? = "sha256:$abc",
        dev: Boolean = true,
    ) = PublishedUpdate.parse(repo, release, link, digest, dev)

    @Test
    fun `rejects old queued jobs invalid digests and unrelated release URLs`() {
        for (bad in listOf(null, "", abc, "sha512:$abc", "sha256:${abc.dropLast(1)}", "sha256:${"z".repeat(64)}")) {
            assertNull(update(digest = bad))
        }
        assertNull(update(release = null))
        assertNull(update(release = "takimi-dev-208"))
        assertNull(update(url.replace("github.com", "example.invalid")))
        assertNull(update(url.replace(repo, "other/project")))
        assertNull(update(url.replace(name, "fixture.apk")))
        assertNull(update("$url?download=1"))
        assertNull(update(dev = false))
        assertNull(update(url.replace(tag, "v2.0.0"), release = "v2.0.0"))
    }

    @Test
    fun `all five published variants keep their version and exact receipt`() {
        for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86", "universal")) {
            val fileName = "TakimiSU-dev-$abi.apk"
            val selected = requireNotNull(update(url.replace(name, fileName), digest = "sha256:${abc.uppercase()}"))
            assertTrue(selected.matchesVersion(209))
            assertFalse(selected.matchesVersion(208))
            assertFalse(selected.matchesVersion(210))
            assertEquals("$tag · $fileName\nSHA-256 $abc", selected.receipt)
        }
    }

    @Test
    fun `a manual session receives exactly the checked bytes across read boundaries`() = runBlocking {
        val bytes = ByteArray(150_007) { (it % 119).toByte() }
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        val selected = requireNotNull(update(digest = "sha256:$hash"))
        val input = File(cache, "payload.apk").apply { writeBytes(bytes) }
        val destination = ByteArrayOutputStream()
        selected.verify(input, destination)
        assertArrayEquals(bytes, destination.toByteArray())
    }

    @Test
    fun `changed bytes cannot lead to a ready notification or a session commit`() {
        val selected = requireNotNull(update())
        for (scheduled in listOf(true, false)) {
            var delivered = false
            assertThrows(UpdateDigestMismatch::class.java) {
                runBlocking {
                    deliverAppUpdate(
                        cache,
                        scheduled,
                        download = { it.writeText("abc") },
                        verify = { file ->
                            selected.verify(file)
                            file.writeText("abd")
                            if (scheduled) selected.verify(file)
                        },
                        notifyReady = { delivered = true },
                        requestConfirmation = { file ->
                            selected.verify(file, ByteArrayOutputStream())
                            delivered = true
                        },
                    )
                }
            }
            assertFalse(delivered)
            assertFalse(cache.walk().any { it.isFile })
        }
    }
}
// KMK <--
