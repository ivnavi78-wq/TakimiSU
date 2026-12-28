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

object TakimiMetadataStore {
    const val PINNED_PREF_KEY = "takimisu_pinned_manga_ids_v1"
    const val RATINGS_PREF_KEY = "takimisu_manga_ratings_json_v1"
    const val RADAR_QUERIES_PREF_KEY = "takimisu_radar_custom_queries_json_v1"
    const val SHOW_PROGRESS_BAR_PREF_KEY = "takimisu_show_cover_progress_v1"
    const val SHOW_RATING_BADGE_PREF_KEY = "takimisu_show_rating_badge_v1"
    const val SHOW_PIN_BADGE_PREF_KEY = "takimisu_show_pin_badge_v1"
    const val SHOW_NOTE_BADGE_PREF_KEY = "takimisu_show_note_badge_v1"
    const val META_BADGES_COMPACT_PREF_KEY = "takimisu_meta_badges_compact_v1"
    const val META_BADGES_END_PREF_KEY = "takimisu_meta_badges_end_v1"

    private val json = Json { ignoreUnknownKeys = true }

    private val _pinnedIds = MutableStateFlow<Set<Long>>(emptySet())
    val pinnedIds: StateFlow<Set<Long>> = _pinnedIds.asStateFlow()

    private val _ratingsMap = MutableStateFlow<Map<Long, Int>>(emptyMap())
    val ratingsMap: StateFlow<Map<Long, Int>> = _ratingsMap.asStateFlow()

    private val _radarQueriesMap = MutableStateFlow<Map<Long, String>>(emptyMap())
    val radarQueriesMap: StateFlow<Map<Long, String>> = _radarQueriesMap.asStateFlow()

    @Volatile
    private var loaded = false

    private val lock = Any()

    // KMK -->
    internal fun reloadAfterRollback(store: PreferenceStore) = synchronized(lock) {
        loaded = false
        ensureLoaded(store)
    }

    internal fun <T> withRestoreLock(block: () -> T): T = synchronized(lock, block)
    // KMK <--

    fun ensureLoaded(preferenceStore: PreferenceStore = Injekt.get()) {
        if (loaded) return
        synchronized(lock) {
            if (loaded) return
            _pinnedIds.value = preferenceStore.getStringSet(PINNED_PREF_KEY, emptySet()).get()
                .mapNotNull { it.toLongOrNull() }
                .toSet()

            val rawRatings = preferenceStore.getString(RATINGS_PREF_KEY, "{}").get()
            val parsedRatings = runCatching {
                json.decodeFromString<Map<String, Int>>(rawRatings)
            }.getOrElse { return }
            _ratingsMap.value = parsedRatings.mapNotNull { (k, v) ->
                val id = k.toLongOrNull() ?: return@mapNotNull null
                if (v in 1..10) id to v else null
            }.toMap()

            val rawQueries = preferenceStore.getString(RADAR_QUERIES_PREF_KEY, "{}").get()
            val parsedQueries = runCatching {
                json.decodeFromString<Map<String, String>>(rawQueries)
            }.getOrElse { return }
            _radarQueriesMap.value = parsedQueries.mapNotNull { (k, v) ->
                val id = k.toLongOrNull() ?: return@mapNotNull null
                val trimmed = v.trim()
                if (trimmed.isEmpty()) null else id to trimmed
            }.toMap()

            loaded = true
        }
    }

    fun isPinned(mangaId: Long): Boolean {
        ensureLoaded()
        return mangaId in _pinnedIds.value
    }

    fun togglePin(mangaId: Long, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return false
            val current = _pinnedIds.value
            val nowPinned = mangaId !in current
            val updated = if (nowPinned) current + mangaId else current - mangaId
            _pinnedIds.value = updated
            preferenceStore.getStringSet(PINNED_PREF_KEY, emptySet()).set(updated.map { it.toString() }.toSet())
            return nowPinned
        }
    }

    fun togglePinBatch(mangaIds: Collection<Long>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        if (mangaIds.isEmpty()) return false
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return false
            val current = _pinnedIds.value
            val allPinned = mangaIds.all { it in current }
            val updated = if (allPinned) current - mangaIds.toSet() else current + mangaIds
            _pinnedIds.value = updated
            preferenceStore.getStringSet(PINNED_PREF_KEY, emptySet()).set(updated.map { it.toString() }.toSet())
            return !allPinned
        }
    }

    fun getRating(mangaId: Long): Int {
        ensureLoaded()
        return _ratingsMap.value[mangaId] ?: 0
    }

    fun setRating(mangaId: Long, rating: Int, preferenceStore: PreferenceStore = Injekt.get()) {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return
            val updated = if (rating in 1..10) {
                _ratingsMap.value + (mangaId to rating)
            } else {
                _ratingsMap.value - mangaId
            }
            _ratingsMap.value = updated
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            preferenceStore.getString(RATINGS_PREF_KEY, "{}").set(serialized)
        }
    }

    fun getRadarQuery(mangaId: Long): String {
        ensureLoaded()
        return _radarQueriesMap.value[mangaId].orEmpty()
    }

    fun setRadarQuery(mangaId: Long, query: String, preferenceStore: PreferenceStore = Injekt.get()) {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return
            val trimmed = query.trim()
            val updated = if (trimmed.isEmpty()) {
                _radarQueriesMap.value - mangaId
            } else {
                _radarQueriesMap.value + (mangaId to trimmed)
            }
            _radarQueriesMap.value = updated
            val serialized = json.encodeToString(updated.mapKeys { it.key.toString() })
            preferenceStore.getString(RADAR_QUERIES_PREF_KEY, "{}").set(serialized)
        }
    }

    fun exportPinned(preferenceStore: PreferenceStore = Injekt.get()): Set<String> {
        ensureLoaded(preferenceStore)
        return _pinnedIds.value.map { it.toString() }.toSet()
    }

    fun exportPinnedStrict(preferenceStore: PreferenceStore = Injekt.get()): Set<String> = synchronized(lock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        _pinnedIds.value.map { it.toString() }.toSet()
    }

    fun importPinned(ids: Set<String>, preferenceStore: PreferenceStore = Injekt.get()) {
        importPinnedChecked(ids, preferenceStore)
    }

    fun importPinnedChecked(ids: Set<String>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded || ids.any { (it.toLongOrNull() ?: 0L) <= 0L }) return false
            val merged = _pinnedIds.value + ids.map { it.toLong() }
            val pref = preferenceStore.getStringSet(PINNED_PREF_KEY, emptySet())
            // KMK -->
            val ok = preferenceStore.commitMetadata(pref, merged.map { it.toString() }.toSet()) {
                _pinnedIds.value = merged
            }
            if (!ok) loaded = false
            return ok
            // KMK <--
        }
    }

    fun exportRatings(preferenceStore: PreferenceStore = Injekt.get()): Map<String, Int> {
        ensureLoaded(preferenceStore)
        return _ratingsMap.value.mapKeys { it.key.toString() }
    }

    fun exportRatingsStrict(preferenceStore: PreferenceStore = Injekt.get()): Map<String, Int> = synchronized(lock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        _ratingsMap.value.mapKeys { it.key.toString() }
    }

    fun importRatings(map: Map<String, Int>, preferenceStore: PreferenceStore = Injekt.get()) {
        importRatingsChecked(map, preferenceStore)
    }

    fun importRatingsChecked(map: Map<String, Int>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded || map.any { (key, value) -> (key.toLongOrNull() ?: 0L) <= 0L || value !in 1..10 }) return false
            val merged = _ratingsMap.value.toMutableMap()
            map.forEach { (k, v) -> merged[k.toLong()] = v }
            val serialized = json.encodeToString(merged.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(RATINGS_PREF_KEY, "{}")
            // KMK -->
            val ok = preferenceStore.commitMetadata(pref, serialized) {
                _ratingsMap.value = merged
            }
            if (!ok) loaded = false
            return ok
            // KMK <--
        }
    }
    fun exportRadarQueries(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> {
        ensureLoaded(preferenceStore)
        return _radarQueriesMap.value.mapKeys { it.key.toString() }
    }

    fun exportRadarQueriesStrict(preferenceStore: PreferenceStore = Injekt.get()): Map<String, String> = synchronized(lock) {
        ensureLoaded(preferenceStore)
        check(loaded) { "Backup preference store unavailable" }
        _radarQueriesMap.value.mapKeys { it.key.toString() }
    }

    fun importRadarQueries(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()) {
        importRadarQueriesChecked(map, preferenceStore)
    }

    fun importRadarQueriesChecked(map: Map<String, String>, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded || map.any { (key, value) -> (key.toLongOrNull() ?: 0L) <= 0L || value.isBlank() }) return false
            val merged = _radarQueriesMap.value.toMutableMap()
            map.forEach { (k, v) -> merged[k.toLong()] = v.trim() }
            val serialized = json.encodeToString(merged.mapKeys { it.key.toString() })
            val pref = preferenceStore.getString(RADAR_QUERIES_PREF_KEY, "{}")
            // KMK -->
            val ok = preferenceStore.commitMetadata(pref, serialized) {
                _radarQueriesMap.value = merged
            }
            if (!ok) loaded = false
            return ok
            // KMK <--
        }
    }
    fun migrateMangaId(fromId: Long, toId: Long, replace: Boolean, preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        if (fromId <= 0L || toId <= 0L || fromId == toId) return false
        ensureLoaded(preferenceStore)
        synchronized(lock) {
            if (!loaded) return false
            if (fromId in _pinnedIds.value) {
                val updated = _pinnedIds.value + toId - (if (replace) setOf(fromId) else emptySet())
                val pref = preferenceStore.getStringSet(PINNED_PREF_KEY, emptySet())
                if (pref !is AndroidPreference<Set<String>> || !pref.setCommitted(updated.map { it.toString() }.toSet())) return false
                _pinnedIds.value = updated
            }
            val rating = _ratingsMap.value[fromId]
            if (rating != null) {
                val updated = _ratingsMap.value.toMutableMap()
                if (!updated.containsKey(toId)) updated[toId] = rating
                if (replace && updated[toId] == rating) updated.remove(fromId)
                val pref = preferenceStore.getString(RATINGS_PREF_KEY, "{}")
                if (pref !is AndroidPreference<String> || !pref.setCommitted(json.encodeToString(updated.mapKeys { it.key.toString() }))) return false
                _ratingsMap.value = updated
            }
            val query = _radarQueriesMap.value[fromId]
            if (!query.isNullOrBlank()) {
                val updated = _radarQueriesMap.value.toMutableMap()
                if (updated[toId].isNullOrBlank()) updated[toId] = query
                if (replace && updated[toId] == query) updated.remove(fromId)
                val pref = preferenceStore.getString(RADAR_QUERIES_PREF_KEY, "{}")
                if (pref !is AndroidPreference<String> || !pref.setCommitted(json.encodeToString(updated.mapKeys { it.key.toString() }))) return false
                _radarQueriesMap.value = updated
            }
            return true
        }
    }
}
