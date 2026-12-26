package eu.kanade.tachiyomi.util.storage

import android.util.AtomicFile
import java.io.File

// KMK -->
/** A failed start cannot publish a new file. Once writing starts, require verified bytes. */
internal fun AtomicFile.writeVerified(payload: ByteArray, onUncertainWrite: () -> Unit = {}) {
    // An unresolved legacy backup can replace the base inside startWrite(). Do not overwrite either generation.
    check(!File(baseFile.path + ".bak").exists()) { "Unresolved atomic file recovery" }
    val stream = startWrite()
    try {
        check(VerifiedPayloadWriter.write(payload, { stream }, ::finishWrite, ::failWrite, ::readFully)) {
            "Atomic file verification failed"
        }
    } catch (failure: Exception) {
        onUncertainWrite()
        throw failure
    }
}
// KMK <--
