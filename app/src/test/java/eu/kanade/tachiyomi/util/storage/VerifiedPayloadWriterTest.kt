package eu.kanade.tachiyomi.util.storage

import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream

class VerifiedPayloadWriterTest {
    private val payload = byteArrayOf(1, 2, 3)

    @Test
    fun `successful finish must match persisted bytes`() {
        val stream = ByteArrayOutputStream()
        var finished = false
        check(
            VerifiedPayloadWriter.write(payload, { stream }, { finished = true }, { error("unexpected rollback") }) {
                check(finished)
                stream.toByteArray()
            },
        )
    }

    @Test
    fun `silent failed replacement never verifies success`() {
        var rolledBack = false
        check(
            !VerifiedPayloadWriter.write(payload, { ByteArrayOutputStream() }, {}, { rolledBack = true }) {
                byteArrayOf(9)
            },
        )
        check(!rolledBack)
    }

    @Test
    fun `write failure invokes rollback and skips readback`() {
        val failure = IOException("fixture write failure")
        val stream = object : OutputStream() {
            override fun write(value: Int) {
                throw failure
            }
        }
        var rolledBack = false
        val thrown = runCatching {
            VerifiedPayloadWriter.write(payload, { stream }, { error("unexpected finish") }, { rolledBack = true }) {
                error("unexpected readback")
            }
        }.exceptionOrNull()
        check(thrown === failure && rolledBack)
    }

    @Test
    fun `cleanup failure does not hide original finish failure`() {
        val failure = IOException("fixture finish failure")
        val cleanup = IOException("fixture cleanup failure")
        val thrown = runCatching {
            VerifiedPayloadWriter.write(payload, { ByteArrayOutputStream() }, { throw failure }, { throw cleanup }) {
                error("unexpected readback")
            }
        }.exceptionOrNull()
        check(thrown === failure)
        check(failure.suppressed.single() === cleanup)
    }

    @Test
    fun `readback failure does not roll back a finished stream`() {
        val failure = IOException("fixture read failure")
        var finished = false
        var rolledBack = false
        val thrown = runCatching {
            VerifiedPayloadWriter.write(payload, { ByteArrayOutputStream() }, { finished = true }, { rolledBack = true }) {
                throw failure
            }
        }.exceptionOrNull()
        check(thrown === failure && finished && !rolledBack)
    }

    @Test
    fun `failed start does not use a nonexistent stream`() {
        val failure = IOException("fixture start failure")
        val thrown = runCatching {
            VerifiedPayloadWriter.write<OutputStream>(payload, { throw failure }, { error("unexpected finish") }, { error("unexpected rollback") }) {
                error("unexpected readback")
            }
        }.exceptionOrNull()
        check(thrown === failure)
    }
}
