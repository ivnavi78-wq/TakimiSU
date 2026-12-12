package eu.kanade.tachiyomi.util.storage

import android.util.AtomicFile

// KMK -->
/** Detect silent replacement failures before publishing a durable state change. */
internal fun AtomicFile.writeVerified(payload: ByteArray) {
    check(VerifiedPayloadWriter.write(payload, ::startWrite, ::finishWrite, ::failWrite, ::readFully)) {
        "Atomic file verification failed"
    }
}
// KMK <--
