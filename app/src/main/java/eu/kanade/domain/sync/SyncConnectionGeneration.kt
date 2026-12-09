package eu.kanade.domain.sync

import java.util.concurrent.atomic.AtomicLong

/** Process-local generation for changes through the sync settings API, including ABA. */
internal object SyncConnectionGeneration {
    private val generation = AtomicLong()
    fun current(): Long = generation.get()
    fun invalidate() {
        generation.incrementAndGet()
    }
}
