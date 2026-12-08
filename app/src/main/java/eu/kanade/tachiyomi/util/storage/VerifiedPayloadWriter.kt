package eu.kanade.tachiyomi.util.storage

import java.io.OutputStream

/** Verify observable persisted bytes before the caller publishes its in-memory state. */
internal object VerifiedPayloadWriter {
    fun <S : OutputStream> write(
        payload: ByteArray,
        start: () -> S,
        finish: (S) -> Unit,
        fail: (S) -> Unit,
        readBack: () -> ByteArray,
    ): Boolean {
        val stream = start()
        try {
            stream.write(payload)
            finish(stream)
        } catch (failure: Exception) {
            try {
                fail(stream)
            } catch (cleanup: Exception) {
                if (cleanup !== failure) failure.addSuppressed(cleanup)
            }
            throw failure
        }
        // A completed finish call is not proof that the replacement succeeded.
        // Do not call fail() after a completed finish: that stream no longer owns a write.
        return readBack().contentEquals(payload)
    }
}
