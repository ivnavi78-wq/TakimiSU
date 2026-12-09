package eu.kanade.tachiyomi.data.library

import eu.kanade.tachiyomi.BuildConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

/** Latest manual, anonymous checks for a single build; no session or reading identifiers. */
@Serializable
internal data class TakimiManualDiagnostics(
    val versionCode: Int = BuildConfig.VERSION_CODE,
    val observations: Map<String, String> = emptyMap(),
    val libraryProbe: LibraryProbe? = null,
    val memoryProbe: MemoryProbe? = null,
) {
    @Serializable
    data class LibraryProbe(val elapsedMs: Long, val titles: Int, val chapters: Long)

    @Serializable
    data class MemoryProbe(val javaUsedBytes: Long, val nativeAllocatedBytes: Long, val pssKb: Int)

    companion object {
        private val key = Preference.appStateKey("takimisu_manual_diagnostics_v1")
        // Always persist versionCode, even when it equals the current build default.
        private val codec = Json { encodeDefaults = true }

        private fun preference(store: PreferenceStore) = store.getString(key, "")

        private fun readCurrent(store: PreferenceStore, versionCode: Int): TakimiManualDiagnostics =
            runCatching { codec.decodeFromString(serializer(), preference(store).get()) }
                .getOrNull()
                ?.takeIf { it.versionCode == versionCode }
                ?: TakimiManualDiagnostics(versionCode)

        fun read(store: PreferenceStore, consent: String, versionCode: Int = BuildConfig.VERSION_CODE): TakimiManualDiagnostics {
            var result = TakimiManualDiagnostics(versionCode)
            LibraryUpdateSummary.withConsent(store, consent) { result = readCurrent(store, versionCode) }
            return result
        }

        fun update(
            store: PreferenceStore,
            consent: String,
            transform: (TakimiManualDiagnostics) -> TakimiManualDiagnostics,
        ): TakimiManualDiagnostics? {
            var result: TakimiManualDiagnostics? = null
            LibraryUpdateSummary.withConsent(store, consent) {
                val updated = transform(readCurrent(store, BuildConfig.VERSION_CODE))
                preference(store).set(codec.encodeToString(serializer(), updated))
                result = updated
            }
            return result
        }

        internal fun clear(store: PreferenceStore) {
            preference(store).delete()
        }
    }
}
