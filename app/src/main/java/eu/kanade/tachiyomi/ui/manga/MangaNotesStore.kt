package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.data.backup.restore.commitMetadata
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object MangaNotesStore {
    const val NOTES_PREF_KEY = "takimisu_manga_notes_json_v1"

    private val json = Json { ignoreUnknownKeys = true }
    private val lock = Any()

    // KMK -->
    internal fun reloadAfterRollback(store: PreferenceStore) = synchronized(lock) {
        loaded = false
        ensureLoaded(store)
    }

    internal fun <T> withRestoreLock(block: () -> T): T = synchronized(lock, block)
    // KMK <--
    private val _notesMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val notesMap: StateFlow<Map<Long, String>> = _notesMap.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            val raw = preferenceStore.getString(NOTES_PREF_KEY, "{}").get()
            val parsed: Map<String, String> = runCatching {
                json.decodeFromString<Map<String, String>>(raw)
            }.getOrElse { return }
            _notesMap.value = parsed.mapNotNull { (k, v) ->
                val id = k.toLongOrNull() ?: return@mapNotNull null
                val trimmed = v.trim()
                if (trimmed.isEmpty()) null else id to trimmed
            }.toMap()
            loaded = true
        }
    }

    fun setNote(mangaId: Long, text: String, preferenceStore: PreferenceStore = Injekt.get()) {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return
            val trimmed = text.trim()
            val updated = if (trimmed.isEmpty()) {
                _notesMap.value - mangaId
            } else {
                _notesMap.value + (mangaId to trimmed)
            }
            _notesMap.value = updated
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            preferenceStore.getString(NOTES_PREF_KEY, "{}").set(serialized)
        }
    }

    fun exportMap(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> {
        ensureLoaded(preferenceStore)
        return _notesMap.value.mapKeys { it.key.toString() }
    }

    fun exportMapStrict(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> = synchronized(lock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        _notesMap.value.mapKeys { it.key.toString() }
    }

    fun importMap(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()) {
        importMapChecked(map, preferenceStore)
    }

    fun importMapChecked(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded || map.any { (key, value) -> (key.toLongOrNull() ?: 0L) <= 0L || value.isBlank() }) return false
            val merged = _notesMap.value.toMutableMap()
            map.forEach { (k, v) -> merged[k.toLong()] = v.trim() }
            val serialized = json.encodeToString(merged.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(NOTES_PREF_KEY, "{}")
            // KMK -->
            val ok = preferenceStore.commitMetadata(pref, serialized) {
                _notesMap.value = merged
            }
            if (!ok) loaded = false
            return ok
            // KMK <--
        }
    }

    fun findMangaIdsMatching(query: String): Set<Long> {
        ensureLoaded()
        val q = query.trim().lowercase().replace('ё', 'е')
        if (q.length < 2) return emptySet()
        return _notesMap.value.entries
            .asSequence()
            .filter { (_, note) -> note.lowercase().replace('ё', 'е').contains(q) }
            .map { it.key }
            .toSet()
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return false
            val note = _notesMap.value[fromId] ?: return true
            val updated = _notesMap.value.toMutableMap()
            // KMK -->
            updated[toId] = mergeMigrationNotes(updated[toId].orEmpty(), note)
            // KMK <--
            if (replace) updated.remove(fromId)
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(NOTES_PREF_KEY, "{}")
            if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) return false
            _notesMap.value = updated
            return true
        }
    }
}
