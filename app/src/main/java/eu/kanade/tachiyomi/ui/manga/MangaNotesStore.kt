package eu.kanade.tachiyomi.ui.manga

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
            if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) {
                loaded = false
                return false
            }
            _notesMap.value = merged
            return true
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
            val existing = updated[toId].orEmpty()
            updated[toId] = if (existing.isBlank()) {
                note
            } else if (existing == note || existing.endsWith("\n\n$note")) {
                existing
            } else {
                "$existing\n\n$note"
            }
            if (replace) updated.remove(fromId)
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(NOTES_PREF_KEY, "{}")
            if (pref !is AndroidPreference<String> || !pref.setCommitted(serialized)) return false
            _notesMap.value = updated
            return true
        }
    }
}
