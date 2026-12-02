package eu.kanade.tachiyomi.ui.manga

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object MangaNotesStore {
    const val NOTES_PREF_KEY = "takimisu_manga_notes_json_v1"

    private val json = Json { ignoreUnknownKeys = true }
    private val _notesMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val notesMap: StateFlow<Map<Long, String>> = _notesMap.asStateFlow()

    @Volatile
    private var loaded = false

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        loaded = true
        val raw = preferenceStore.getString(NOTES_PREF_KEY, "{}").get()
        val parsed: Map<String, String> = runCatching {
            json.decodeFromString<Map<String, String>>(raw)
        }.getOrDefault(emptyMap())
        _notesMap.value = parsed.mapNotNull { (k, v) ->
            val id = k.toLongOrNull() ?: return@mapNotNull null
            val trimmed = v.trim()
            if (trimmed.isEmpty()) null else id to trimmed
        }.toMap()
    }

    fun setNote(mangaId: Long, text: String, preferenceStore: PreferenceStore = Injekt.get()) {
        ensureLoaded(preferenceStore)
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

    fun exportMap(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> {
        ensureLoaded(preferenceStore)
        return _notesMap.value.mapKeys { it.key.toString() }
    }

    fun importMap(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()) {
        ensureLoaded(preferenceStore)
        val merged = _notesMap.value.toMutableMap()
        map.forEach { (k, v) ->
            val id = k.toLongOrNull() ?: return@forEach
            val trimmed = v.trim()
            if (trimmed.isNotEmpty()) merged[id] = trimmed
        }
        _notesMap.value = merged
        val serialized = json.encodeToString(merged.mapKeys { it.key.toString() })
        preferenceStore.getString(NOTES_PREF_KEY, "{}").set(serialized)
    }

    fun findMangaIdsMatching(query: String): Set<Long> {
        ensureLoaded()
        val q = query.trim()
        if (q.length < 2) return emptySet()
        return _notesMap.value.entries
            .asSequence()
            .filter { (_, note) -> note.contains(q, ignoreCase = true) }
            .map { it.key }
            .toSet()
    }

    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean, preferenceStore: PreferenceStore = Injekt.get()) {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return
        ensureLoaded(preferenceStore)
        val note = _notesMap.value[fromId] ?: return
        val updated = _notesMap.value.toMutableMap()
        if (updated[toId].isNullOrBlank()) {
            updated[toId] = note
        }
        if (replace) {
            updated.remove(fromId)
        }
        _notesMap.value = updated
        val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
        preferenceStore.getString(NOTES_PREF_KEY, "{}").set(serialized)
    }
}
