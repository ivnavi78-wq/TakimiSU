package eu.kanade.tachiyomi.util.storage

import android.util.AtomicFile

// KMK -->
/** A failed start cannot publish a new file. Once writing starts, require verified bytes. */
internal fun AtomicFile.writeVerified(payload: ByteArray, onUncertainWrite: () -> Unit = {}) {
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
