package eu.kanade.tachiyomi.data.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

@Serializable
internal data class LibraryUpdateSummary(
    val elapsedMillis: Long,
    val queued: Int,
    val successful: Int,
    val deferred: Int,
    val skipped: Int,
    val failed: Int,
    val newTitles: Int,
    val newChapters: Long,
    val status: String,
) {
    val unfinished: Int get() = (queued - successful - deferred - skipped - failed).coerceAtLeast(0)

    fun displayText(): String {
        val seconds = elapsedMillis / 1000
        val duration = "${seconds / 60} мин ${seconds % 60} с"
        val state = when (status) {
            "completed" -> if (failed + deferred + unfinished > 0) "Завершено частично" else "Завершено"
            "cancelled" -> "Отменено"
            else -> "Прервано ошибкой"
        }
        return "$state • $duration\nВ очереди: $queued • Успешно: $successful\nОтложено: $deferred • Пропущено: $skipped • Ошибки: $failed\nНе завершено: $unfinished • Новых непрочитанных глав: $newChapters (тайтлов: $newTitles)"
    }

    companion object {
        private val key = Preference.appStateKey("takimisu_last_library_update_summary_v1")

        fun preference(store: PreferenceStore) = store.getString(key, "")

        fun decode(raw: String): LibraryUpdateSummary? =
            runCatching { Json.decodeFromString(serializer(), raw) }.getOrNull()

        fun save(store: PreferenceStore, summary: LibraryUpdateSummary) {
            preference(store).set(Json.encodeToString(serializer(), summary))
        }
    }
}
