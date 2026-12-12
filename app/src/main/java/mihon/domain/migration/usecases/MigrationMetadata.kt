package mihon.domain.migration.usecases

import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.ScanlatorPinEntry
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.ScanGpuPreset
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer

// KMK -->
/** Only the two affected rows. Never serialize notes or copy an entire settings map into the journal. */
internal data class MigrationMetadata(
    private val note: String?,
    private val pinned: Boolean,
    private val rating: Int?,
    private val radarQuery: String?,
    private val scanlator: ScanlatorPinEntry?,
    private val reader: Pair<ScanGpuPreset?, Float?>,
) {
    companion object {
        fun load(id: Long): MigrationMetadata {
            MangaNotesStore.ensureLoaded()
            TakimiMetadataStore.ensureLoaded()
            TakimiScanEnhancer.ensureLoaded()
            return current(id)
        }

        // Memory reads only, including when called immediately before the SQL removal.
        fun current(id: Long) = MigrationMetadata(
            MangaNotesStore.notesMap.value[id],
            id in TakimiMetadataStore.pinnedIds.value,
            TakimiMetadataStore.ratingsMap.value[id],
            TakimiMetadataStore.radarQueriesMap.value[id],
            TakimiScanlatorPinStore.pinsByManga.value[id],
            TakimiScanEnhancer.readerOverrides(id),
        )
    }

    override fun toString() = "MigrationMetadata(redacted)"
}
// KMK <--
