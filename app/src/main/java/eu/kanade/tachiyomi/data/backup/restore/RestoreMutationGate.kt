package eu.kanade.tachiyomi.data.backup.restore

import kotlinx.coroutines.sync.Mutex

/** Serializes manual restore and cloud sync within the application process. */
internal object RestoreMutationGate {
    val mutex = Mutex()
}
