package eu.kanade.tachiyomi.network

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// KMK -->
/**
 * KeiSource rejects a second getMangaUpdate for the same URL. The caller's requested parts and
 * chapter snapshots can differ, so serialize those calls without sharing results. Hold no database
 * or source-wide lock while waiting. Drop the URL as soon as the last caller leaves.
 */
internal object MangaUpdateAccess {
    const val REMANGA = "eu.kanade.tachiyomi.extension.ru.remanga.Remanga"
    const val KEI_SOURCE = "keiyoushi.source.KeiSource"

    private class Key(val owner: Any, val url: String) {
        override fun hashCode() = System.identityHashCode(owner) * 31 + url.hashCode()
        override fun equals(other: Any?) = other is Key && owner === other.owner && url == other.url
    }

    private val slots = KeyedMutex<Key>()

    suspend fun <T> run(source: Any, url: String, block: suspend () -> T): T {
        if (source.javaClass.superclass?.name != KEI_SOURCE) return block()
        return serialize(source, url, block)
    }

    internal suspend fun <T> serialize(source: Any, url: String, block: suspend () -> T): T {
        return slots.withLock(Key(source, url), block)
    }

    // Some guest responses return the input search card with only a login notice as description.
    // This is neither a confirmed identity nor metadata that should replace an existing synopsis.
    fun unavailableDetails(implementation: String, description: String?): Boolean =
        implementation == REMANGA && description?.trim()?.trimEnd('\uFE0E', '\uFE0F') in setOf(
            "Для просмотра контента необходима авторизация через WebView🌎",
            "Для просмотра контента необходима авторизация через WebView",
        )
}

internal class KeyedMutex<K> {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)
    private val entries = mutableMapOf<K, Entry>()

    suspend fun <T> withLock(key: K, block: suspend () -> T): T {
        val entry = synchronized(entries) { entries.getOrPut(key) { Entry() }.also { it.users++ } }
        try {
            return entry.mutex.withLock {
                currentCoroutineContext().ensureActive()
                block()
            }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(key)
            }
        }
    }
}
// KMK <--
