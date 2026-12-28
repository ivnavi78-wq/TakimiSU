package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.data.backup.restore.PortableRestoreBatch
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.RestorePreferenceBatch
import eu.kanade.tachiyomi.ui.library.CategoryAutoRule
import eu.kanade.tachiyomi.ui.library.FrozenMangaRecord
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.reader.BannerHashEntry
import eu.kanade.tachiyomi.ui.reader.PageBookmarkEntry
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import eu.kanade.tachiyomi.ui.reader.TakimiTextCruiseControl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.data.DatabaseHandler
import tachiyomi.data.manga.MangaMapper
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetFavorites
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Serializable
data class TakimiPrefBundle(
    val booleans: Map<String, Boolean> = emptyMap(),
    val ints: Map<String, Int> = emptyMap(),
    val floats: Map<String, Float> = emptyMap(),
    val strings: Map<String, String> = emptyMap(),
    val stringSets: Map<String, Set<String>> = emptyMap(),
)

@Serializable
data class TakimiBackupV2(
    val schemaVersion: Int = 2,
    val app: String = TakimiBackupManager.APP_SIGNATURE,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val prefs: TakimiPrefBundle = TakimiPrefBundle(),
    val notes: Map<String, String> = emptyMap(),
    val pinnedMangaIds: Set<String> = emptySet(),
    val ratings: Map<String, Int> = emptyMap(),
    val customRadarQueries: Map<String, String> = emptyMap(),
    val scanPresets: Map<String, String> = emptyMap(),
    val mangaAutoScrollSpeeds: Map<String, Float> = emptyMap(),
    val chapterBridges: List<ChapterBridgeLink> = emptyList(),
    val scanlatorPins: List<ScanlatorPinEntry> = emptyList(),
)

/**
 * Адаптер подключения сторов, чтобы менеджер не зависел от внутренних полей других классов.
 */
data class TakimiBackupAdapters(
    val exportNotes: (PreferenceStore) -> Map<String, String> = { error("Backup adapter unavailable") },
    val importNotes: (Map<String, String>, PreferenceStore) -> Boolean = { _, _ -> false },
    val exportPinnedIds: (PreferenceStore) -> Set<String> = { error("Backup adapter unavailable") },
    val importPinnedIds: (Set<String>, PreferenceStore) -> Boolean = { _, _ -> false },
    val exportRatings: (PreferenceStore) -> Map<String, Int> = { error("Backup adapter unavailable") },
    val importRatings: (Map<String, Int>, PreferenceStore) -> Boolean = { _, _ -> false },
    val exportRadarQueries: (PreferenceStore) -> Map<String, String> = { error("Backup adapter unavailable") },
    val importRadarQueries: (Map<String, String>, PreferenceStore) -> Boolean = { _, _ -> false },
    val exportScanPresets: (PreferenceStore) -> Map<String, String> = { error("Backup adapter unavailable") },
    val importScanPresets: (Map<String, String>, PreferenceStore) -> Boolean = { _, _ -> false },
    val exportAutoScrollSpeeds: (PreferenceStore) -> Map<String, Float> = { error("Backup adapter unavailable") },
    val importAutoScrollSpeeds: (Map<String, Float>, PreferenceStore) -> Boolean = { _, _ -> false },
    val importLegacyV1: ((String, PreferenceStore) -> Boolean)? = null,
)

data class TakimiBackupImportResult(
    val success: Boolean,
    val message: String,
    val schemaVersion: Int = 0,
    val matchedMangaCount: Int = 0,
    val unmatchedMangaCount: Int = 0,
    // KMK --> Only problems encountered while applying data that was actually present.
    val restoreFailures: Map<String, Int> = emptyMap(),
    // KMK <--
)

@Serializable
data class PortableMangaMeta(
    val sourceId: Long,
    val url: String,
    val note: String? = null,
    val pinned: Boolean = false,
    val rating: Int = 0,
    val radarQuery: String? = null,
    val scanPreset: String? = null,
    val autoScrollSpeed: Float? = null,
    val scanlatorPin: String? = null,
    val scanlatorManual: Boolean = false,
    val radarIgnored: Boolean = false,
    val freezeExempt: Boolean = false,
    val categoryManualLocked: Boolean = false,
)

@Serializable
data class PortableMangaRef(
    val sourceId: Long,
    val url: String,
)

@Serializable
data class PortableMangaPair(
    val firstSourceId: Long,
    val firstUrl: String,
    val secondSourceId: Long,
    val secondUrl: String,
)

@Serializable
data class PortableCategoryRule(
    val categoryName: String,
    val rule: CategoryAutoRule,
)

@Serializable
data class PortablePageBookmark(
    val sourceId: Long,
    val mangaUrl: String,
    val chapterUrl: String = "",
    val chapterNumber: Double,
    val chapterName: String = "",
    val pageIndex: Int,
    val label: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
    // KMK -->
    // Null only in legacy exports. Empty means a verified uncredited release.
    val chapterScanlator: String? = null,
    // KMK <--
)

@Serializable
data class PortableBridgeRead(
    val donorSourceId: Long,
    val donorUrl: String,
    val chapterUrl: String,
    val chapterName: String,
    val chapterNumber: Double,
)

@Serializable
data class PortableBridgeLink(
    val primarySourceId: Long,
    val primaryUrl: String,
    val bridgeSourceId: Long,
    val bridgeSourceName: String,
    val bridgeUrl: String,
    val bridgeTitle: String = "",
    val maxBridgedChapter: Double,
    val maxReadBridgedChapter: Double = -1.0,
    val readChapterNumbers: List<Double> = emptyList(),
    val readRecords: List<PortableBridgeRead> = emptyList(),
)

@Serializable
data class PortableFrozenRecord(
    val sourceId: Long,
    val url: String,
    val originalCategoryNames: List<String> = emptyList(),
    val frozenCategoryName: String = TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME,
    val lastKnownChapterNumber: Double = -1.0,
    val lastKnownChapterTimestamp: Long = 0L,
    val frozenAtMillis: Long = System.currentTimeMillis(),
)

@Serializable
data class TakimiPortableTachibkSnapshot(
    val schemaVersion: Int = TakimiBackupManager.CURRENT_SCHEMA_VERSION,
    val app: String = TakimiBackupManager.APP_SIGNATURE,
    val exportedAtMillis: Long = System.currentTimeMillis(),
    val prefs: TakimiPrefBundle = TakimiPrefBundle(),
    val mangaMeta: List<PortableMangaMeta> = emptyList(),
    val categoryRules: List<PortableCategoryRule> = emptyList(),
    val pageBookmarks: List<PortablePageBookmark> = emptyList(),
    val bridges: List<PortableBridgeLink> = emptyList(),
    val frozenRecords: List<PortableFrozenRecord> = emptyList(),
    val dismissedDuplicatePairs: List<PortableMangaPair> = emptyList(),
    val radarBatchCategoryNames: List<String> = emptyList(),
    val frozenCategoryName: String = "",
    val marathonQueue: List<PortableMangaRef> = emptyList(),
    val bannerEntries: List<BannerHashEntry> = emptyList(),
    val bannerHashes: List<Long> = emptyList(),
    val unconfirmedFrozenCount: Int = 0,
)

object TakimiBackupManager {
    const val CURRENT_SCHEMA_VERSION = 3
    const val APP_SIGNATURE = "TakimiSU"

    // Ключ оставлен прежним для полной совместимости с .tachibk от v2.1-v2.4.2
    const val PORTABLE_SNAPSHOT_PREF_KEY = "takimisu_portable_tachibk_v2"
    const val SMART_SHELVES_ENABLED_PREF_KEY = "takimisu_smart_shelves_enabled"
    const val SMART_SHELVES_JSON_PREF_KEY = "takimisu_smart_shelves_json"

    // Ключи с сырыми локальными ID, которые в v3 переносятся через (sourceId, url) и имена категорий
    private val NON_PORTABLE_PREF_KEYS = setOf(
        PORTABLE_SNAPSHOT_PREF_KEY,
        SourceRadar.IGNORED_MANGA_PREF_KEY,
        SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY,
        TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY,
    )

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private val parseJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // Реестры ключей PreferenceStore, которые входят в бэкап (кэши и health сюда не попадают)
    private val prefRegistryLock = Any()
    private val booleanKeys = mutableMapOf<String, Boolean>()
    private val intKeys = mutableMapOf<String, Int>()
    private val floatKeys = mutableMapOf<String, Float>()
    private val stringKeys = mutableMapOf<String, String>()
    private val stringSetKeys = mutableMapOf<String, Set<String>>()

    @Volatile
    var adapters: TakimiBackupAdapters = TakimiBackupAdapters()

    fun registerPrefKeys(
        booleans: Map<String, Boolean> = emptyMap(),
        ints: Map<String, Int> = emptyMap(),
        floats: Map<String, Float> = emptyMap(),
        strings: Map<String, String> = emptyMap(),
        stringSets: Map<String, Set<String>> = emptyMap(),
    ) {
        synchronized(prefRegistryLock) {
            booleanKeys.putAll(booleans)
            intKeys.putAll(ints)
            floatKeys.putAll(floats)
            stringKeys.putAll(strings)
            stringSetKeys.putAll(stringSets)
        }
    }

    internal fun isRegisteredPortablePreference(key: String): Boolean = synchronized(prefRegistryLock) {
        key !in NON_PORTABLE_PREF_KEYS && (
            key in booleanKeys || key in intKeys || key in floatKeys ||
                key in stringKeys || key in stringSetKeys || key == SMART_SHELVES_ENABLED_PREF_KEY ||
                key == SMART_SHELVES_JSON_PREF_KEY
            )
    }

    // =========================================================================
    // Сквозной переносимый бэкап v3 (для JSON-файла, буфера обмена и .tachibk)
    // =========================================================================

    suspend fun exportPortableJson(
        preferenceStore: PreferenceStore = Injekt.get(),
    ): String = withIOContext {
        if (!RestoreMutationGate.mutex.tryLock()) throw IllegalStateException("Another backup or restore is active")
        try {
            val favorites = Injekt.get<GetFavorites>().await()
            val snapshot = buildPortableSnapshot(favorites, preferenceStore)
            prettyJson.encodeToString(snapshot)
        } finally {
            RestoreMutationGate.mutex.unlock()
        }
    }

    suspend fun importPortableJson(
        rawJson: String,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): TakimiBackupImportResult = withIOContext {
        if (!RestoreMutationGate.mutex.tryLock()) {
            return@withIOContext TakimiBackupImportResult(false, "Уже выполняется резервное копирование, восстановление, синхронизация или миграция")
        }
        try {
            currentCoroutineContext().ensureActive()
            if (!RestoreMutationGate.canRestore(mihon.domain.migration.usecases.TakimiMigrationJournal.recoveryStatus())) {
                return@withIOContext TakimiBackupImportResult(false, "Сначала завершите восстановление прерванной миграции в настройках TakimiSU")
            }
            val trimmed = rawJson.trim()
            if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
                return@withIOContext TakimiBackupImportResult(false, "Файл не содержит корректный JSON-объект")
            }

            val root = runCatching {
                parseJson.parseToJsonElement(trimmed) as? JsonObject
            }.getOrNull() ?: return@withIOContext TakimiBackupImportResult(false, "Не удалось разобрать JSON конфига")

            val schemaVersion = try {
                PortableSnapshotPolicy.validateApp(root)
                PortableSnapshotPolicy.schemaVersion(root)
            } catch (_: IllegalArgumentException) {
                return@withIOContext TakimiBackupImportResult(false, "Некорректный или несовместимый заголовок бэкапа")
            }

            // Переносимый формат v3 (или выгруженный portable-снимок v2 с полем mangaMeta)
            if (schemaVersion >= 3 || (schemaVersion == 2 && PortableEnvelope.hasPortableFields(root))) {
                val snapshot = runCatching {
                    // KMK --> Use the same local-ID guard as native archives before decoding unknown fields away.
                    PortableEnvelope.requireTransferable(root)
                    // KMK <--
                    parseJson.decodeFromJsonElement<TakimiPortableTachibkSnapshot>(root).also(PortableSnapshotPolicy::validate)
                }.getOrElse {
                    return@withIOContext TakimiBackupImportResult(
                        success = false,
                        message = "Повреждённый или несовместимый переносимый бэкап v$schemaVersion",
                        schemaVersion = schemaVersion,
                    )
                }
                val favorites = Injekt.get<GetFavorites>().await()
                return@withIOContext applyPortableSnapshot(snapshot, favorites, preferenceStore)
            }

            // Обратная совместимость со старым JSON v2 (по локальным ID) и v1.x
            importFromJson(trimmed, preferenceStore)
        } finally {
            RestoreMutationGate.mutex.unlock()
        }
    }

    /** Build the portable payload without putting transient export data into SharedPreferences. */
    suspend fun encodePortableSnapshotForTachibk(
        mangas: List<Manga>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): String = compactJson.encodeToString(buildPortableSnapshot(mangas, preferenceStore))

    internal suspend fun encodeNativeSnapshotWithWarnings(mangas: List<Manga>, allowUnconfirmedFrozen: Boolean): Pair<String, Int> {
        val snapshot = buildPortableSnapshot(mangas, Injekt.get(), allowUnconfirmedFrozen)
        return compactJson.encodeToString(snapshot) to snapshot.unconfirmedFrozenCount
    }

    suspend fun preparePortableSnapshotForTachibk(
        mangas: List<Manga>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        try {
            val snapshot = buildPortableSnapshot(mangas, preferenceStore)
            val payload = compactJson.encodeToString(snapshot)
            preferenceStore.getString(PORTABLE_SNAPSHOT_PREF_KEY, "").set(payload)
        } catch (e: Throwable) {
            clearPortableSnapshotPref(preferenceStore)
            throw e
        }
    }

    fun clearPortableSnapshotPref(preferenceStore: PreferenceStore = Injekt.get()) {
        runCatching {
            preferenceStore.getString(PORTABLE_SNAPSHOT_PREF_KEY, "").set("")
        }
    }

    suspend fun restorePortableSnapshotFromTachibk(
        restoredMangas: List<Manga>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): Int {
        RestoreMutationGate.requireNoPendingMigration()
        val raw = preferenceStore.getString(PORTABLE_SNAPSHOT_PREF_KEY, "").get().trim()
        if (raw.isBlank()) return 0

        val snapshot = decodePortableSnapshot(raw)
        val res = applyPortableSnapshot(snapshot, restoredMangas, preferenceStore)
        check(res.success) { res.message }
        clearPortableSnapshotPref(preferenceStore)
        return res.matchedMangaCount
    }

    // KMK --> The preview reads only the top-level notice. Full validation still runs before restore.
    @Serializable
    private data class ArchiveNotice(
        val app: String = APP_SIGNATURE,
        val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
        val unconfirmedFrozenCount: Int = 0,
    )

    internal fun previewOmittedFrozen(raw: String): Int {
        val notice = parseJson.decodeFromString<ArchiveNotice>(raw)
        require(notice.app == APP_SIGNATURE && notice.schemaVersion in 2..CURRENT_SCHEMA_VERSION)
        require(notice.unconfirmedFrozenCount >= 0)
        return notice.unconfirmedFrozenCount
    }
    // KMK <--

    /** Decode before any restore writes; the native backup payload need not enter SharedPreferences. */
    internal fun decodePortableSnapshot(raw: String): TakimiPortableTachibkSnapshot {
        val root = parseJson.parseToJsonElement(raw) as? JsonObject ?: error("Invalid portable backup root")
        PortableSnapshotPolicy.validateApp(root)
        require(PortableSnapshotPolicy.schemaVersion(root, CURRENT_SCHEMA_VERSION) in 2..CURRENT_SCHEMA_VERSION)
        // KMK --> A plain v2 config cannot be projected onto IDs in a different library.
        PortableEnvelope.requireTransferable(root)
        // KMK <--
        return parseJson.decodeFromJsonElement<TakimiPortableTachibkSnapshot>(root).also(PortableSnapshotPolicy::validate)
    }

    // KMK --> Let native restore distinguish inherited omissions from new write failures.
    internal suspend fun restorePortableSnapshot(
        snapshot: TakimiPortableTachibkSnapshot,
        restoredMangas: List<Manga>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): TakimiBackupImportResult {
        RestoreMutationGate.requireNoPendingMigration()
        return applyPortableSnapshot(snapshot, restoredMangas, preferenceStore)
    }
    // KMK <--

    private inline fun <reified T> snapshotPreference(values: Map<String, *>, key: String, default: T): T {
        if (key !in values) return default
        val value = values[key]
        check(value is T) { "Incompatible stored backup preference" }
        if (value is Set<*>) check(value.all { it is String }) { "Invalid stored string set" }
        return value
    }

    private fun buildPrefBundle(
        preferenceStore: PreferenceStore,
        portableOnly: Boolean,
    ): TakimiPrefBundle {
        fun allowed(key: String): Boolean = !portableOnly || key !in NON_PORTABLE_PREF_KEYS

        val boolSnap: Map<String, Boolean>
        val intSnap: Map<String, Int>
        val floatSnap: Map<String, Float>
        val strSnap: Map<String, String>
        val setSnap: Map<String, Set<String>>
        synchronized(prefRegistryLock) {
            boolSnap = booleanKeys.toMap()
            intSnap = intKeys.toMap()
            floatSnap = floatKeys.toMap()
            strSnap = stringKeys.toMap()
            setSnap = stringSetKeys.toMap()
        }

        // Read one preference snapshot; AndroidPreference.get() deletes a wrong-typed value.
        // Export must be non-destructive even when stored data is malformed.
        val storedValues = preferenceStore.getAll()
        val strings = LinkedHashMap<String, String>()
        strSnap.forEach { (k, def) ->
            if (allowed(k)) {
                strings[k] = snapshotPreference(storedValues, k, def)
            }
        }
        // Гарантируем попадание актуального ключа Живых полок
        val shelvesJson = snapshotPreference(storedValues, SMART_SHELVES_JSON_PREF_KEY, "")
        if (shelvesJson.isNotBlank()) {
            strings[SMART_SHELVES_JSON_PREF_KEY] = shelvesJson
        }

        val booleans = LinkedHashMap<String, Boolean>()
        boolSnap.forEach { (k, def) ->
            if (allowed(k)) {
                booleans[k] = snapshotPreference(storedValues, k, def)
            }
        }
        booleans[SMART_SHELVES_ENABLED_PREF_KEY] =
            snapshotPreference(storedValues, SMART_SHELVES_ENABLED_PREF_KEY, true)

        return TakimiPrefBundle(
            booleans = booleans,
            ints = intSnap.filterKeys(::allowed).mapValues { (k, def) -> snapshotPreference(storedValues, k, def) },
            floats = floatSnap.filterKeys(::allowed).mapValues { (k, def) -> snapshotPreference(storedValues, k, def) },
            strings = strings,
            stringSets = setSnap.filterKeys(::allowed).mapValues { (k, def) -> snapshotPreference(storedValues, k, def).toSet() },
        )
    }

    private suspend fun buildPortableSnapshot(
        seedMangas: List<Manga>,
        preferenceStore: PreferenceStore,
        allowUnconfirmedFrozen: Boolean = false,
    ): TakimiPortableTachibkSnapshot = withIOContext {
        val handler = Injekt.get<DatabaseHandler>()
        val currentAdapters = adapters
        val unresolved = linkedMapOf<String, Int>()
        fun count(reason: String, amount: Int) {
            if (amount > 0) unresolved[reason] = (unresolved[reason] ?: 0) + amount
        }

        val notes = currentAdapters.exportNotes(preferenceStore)
        val pinned = currentAdapters.exportPinnedIds(preferenceStore)
        val ratings = currentAdapters.exportRatings(preferenceStore)
        val queries = currentAdapters.exportRadarQueries(preferenceStore)
        val presets = currentAdapters.exportScanPresets(preferenceStore)
        val speeds = currentAdapters.exportAutoScrollSpeeds(preferenceStore)
        val scanlators = TakimiScanlatorPinStore.exportPinsStrict().associateBy { it.mangaId }

        val rawRadarIgnoredIds = preferenceStore.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet()).get()
        val radarIgnoredIds = rawRadarIgnoredIds.mapNotNull { it.toLongOrNull()?.takeIf { id -> id > 0L } }.toSet()
        count("invalid_radar_ignored_id", rawRadarIgnoredIds.size - radarIgnoredIds.size)
        val freezeExemptIds = TakimiLibraryAudit.exportExemptIdsStrict()
        val categoryLockedIds = TakimiCategoryRuleEngine.exportManualLockedIdsStrict()

        val allBookmarks = TakimiPageBookmarkStore.exportAllStrict()
        val allBridges = TakimiChapterBridgeStore.exportLinksStrict()
        val allFrozen = TakimiLibraryAudit.exportFrozenRecordsStrict()
        val marathonIds = TakimiMarathonStore.exportQueueStrict()
        val rawDismissedPairs = TakimiLibraryAudit.exportDismissedDuplicatePairsStrict()

        // Собираем все ID тайтлов, у которых есть любые данные в сторах TakimiSU
        val referencedIds = LinkedHashSet<Long>()
        for ((kind, keys) in listOf(
            "notes" to notes.keys,
            "pins" to pinned,
            "ratings" to ratings.keys,
            "radar_queries" to queries.keys,
            "scan_presets" to presets.keys,
            "scroll_speeds" to speeds.keys,
        )) {
            for (key in keys) {
                val id = key.toLongOrNull()?.takeIf { it > 0L && it.toString() == key }
                if (id == null) count("invalid_$kind", 1) else referencedIds += id
            }
        }
        referencedIds += scanlators.keys
        referencedIds += radarIgnoredIds
        referencedIds += freezeExemptIds
        referencedIds += categoryLockedIds
        allBookmarks.mapTo(referencedIds) { it.mangaId }
        allBridges.mapTo(referencedIds) { it.primaryMangaId }
        allFrozen.mapTo(referencedIds) { it.mangaId }
        referencedIds += marathonIds
        val parsedDismissedPairs = rawDismissedPairs.mapNotNull { key ->
            val parts = key.split('_')
            if (parts.size != 2) return@mapNotNull null
            val a = parts[0].toLongOrNull() ?: return@mapNotNull null
            val b = parts[1].toLongOrNull() ?: return@mapNotNull null
            if (a > 0L && b > 0L && a != b) a to b else null
        }
        count("invalid_duplicate_pair", rawDismissedPairs.size - parsedDismissedPairs.size)
        parsedDismissedPairs.forEach { (a, b) ->
            referencedIds += a
            referencedIds += b
        }

        // Bridge donors have a persisted stable identity, unlike raw owner IDs.
        // The restore path can recreate a missing shadow donor from that identity.
        val requiredOwnerIds = referencedIds.toSet()
        val donorLinksById = allBridges.groupBy { it.bridgeMangaId }
        referencedIds += donorLinksById.keys
        val recoveredDonorTitles = mutableMapOf<Long, String>()
        val getManga = Injekt.get<GetManga>()

        // Every portable metadata owner is in referencedIds. Keep seed ordering
        // for compatibility, but never use a stale seed as evidence for a referenced ID.
        val mangaById = LinkedHashMap<Long, Manga>()
        seedMangas.forEach { mangaById[it.id] = it }
        val liveById = mutableMapOf<Long, Manga>()
        for (ids in referencedIds.filter { it > 0L }.chunked(400)) {
            currentCoroutineContext().ensureActive()
            val rows = handler.awaitList {
                mangasQueries.getPortableMangasByIds(ids, MangaMapper::mapManga)
            }
            rows.filter { it.url.isNotBlank() }.forEach { liveById[it.id] = it }
        }
        // Query only rejected IDs to distinguish missing rows from ambiguous or blank identities.
        val rejectedIds = referencedIds.filterNot { it in liveById }
        val rejectedRows = mutableMapOf<Long, Manga>()
        for (ids in rejectedIds.filter { it > 0L }.chunked(400)) {
            currentCoroutineContext().ensureActive()
            handler.awaitList { mangasQueries.getBackupMangasByIds(ids, MangaMapper::mapManga) }
                .forEach { rejectedRows[it.id] = it }
        }
        for (id in referencedIds) {
            currentCoroutineContext().ensureActive()
            val live = liveById[id]
            if (live == null) {
                mangaById.remove(id)
                val rejected = rejectedRows[id]
                val donorIdentity = donorLinksById[id]?.map { it.bridgeSourceId to it.bridgeUrl }?.distinct()?.singleOrNull()
                if (id > 0L && id !in requiredOwnerIds && rejected == null && donorIdentity != null &&
                    donorIdentity.second.isNotBlank()
                ) {
                    val matches = getManga.awaitAllExact(donorIdentity.second, donorIdentity.first)
                    if (PortableSnapshotPolicy.canRecoverShadowDonor(
                            requiredOwner = false,
                            localRowExists = false,
                            url = donorIdentity.second,
                            exactMatches = matches.size,
                        )
                    ) {
                        recoveredDonorTitles[id] = matches.singleOrNull()?.ogTitle.orEmpty()
                        continue
                    }
                }
                count(
                    when {
                        rejected == null -> "manga_missing"
                        rejected.url.isBlank() -> "manga_blank_url"
                        else -> "manga_ambiguous_or_changed"
                    },
                    1,
                )
            } else {
                mangaById[id] = live
            }
        }

        val entries = mangaById.values.mapNotNull { manga ->
            val idStr = manga.id.toString()
            val note = notes[idStr]
            val isPinned = idStr in pinned
            val rating = ratings[idStr] ?: 0
            val query = queries[idStr]
            val preset = presets[idStr]
            val speed = speeds[idStr]
            val scPin = scanlators[manga.id]
            val isRadarIgnored = manga.id in radarIgnoredIds
            val isFreezeExempt = manga.id in freezeExemptIds
            val isCatLocked = manga.id in categoryLockedIds

            val hasMeta = !note.isNullOrBlank() ||
                isPinned ||
                rating > 0 ||
                !query.isNullOrBlank() ||
                !preset.isNullOrBlank() ||
                speed != null ||
                scPin != null ||
                isRadarIgnored ||
                isFreezeExempt ||
                isCatLocked

            if (!hasMeta) {
                null
            } else {
                PortableMangaMeta(
                    sourceId = manga.source,
                    url = manga.url,
                    note = note,
                    pinned = isPinned,
                    rating = rating,
                    radarQuery = query,
                    scanPreset = preset,
                    autoScrollSpeed = speed,
                    scanlatorPin = scPin?.scanlator,
                    scanlatorManual = scPin?.isManualPin ?: false,
                    radarIgnored = isRadarIgnored,
                    freezeExempt = isFreezeExempt,
                    categoryManualLocked = isCatLocked,
                )
            }
        }

        val categories = Injekt.get<GetCategories>().await()
            .filterNot(Category::isSystemCategory)
        val catNameById = categories.associate { it.id to it.name }

        val uniqueCategoryNames = categories.groupBy { it.name.trim().lowercase() }
            .filter { (name, matches) -> name.isNotBlank() && matches.size == 1 }
            .keys
        fun portableCategoryName(id: Long): String? =
            catNameById[id]?.takeIf { it.trim().lowercase() in uniqueCategoryNames }
        val allRules = TakimiCategoryRuleEngine.exportRulesStrict()
        val portableRules = allRules.mapNotNull { rule ->
            val name = portableCategoryName(rule.categoryId) ?: return@mapNotNull null
            PortableCategoryRule(categoryName = name, rule = rule)
        }
        count("category_rules", allRules.size - portableRules.size)

        val batchCategoryIds = preferenceStore.getStringSet(SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY, emptySet()).get()
        val radarBatchCatNames = batchCategoryIds
            .mapNotNull { it.toLongOrNull()?.let(::portableCategoryName) }
            .distinct()
        count("radar_categories", batchCategoryIds.size - radarBatchCatNames.size)
        val frozenCatId = preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L).get()
        val frozenCatName = portableCategoryName(frozenCatId).orEmpty()
        if (frozenCatId > 0L && frozenCatName.isBlank()) count("frozen_category", 1)

        // Only fetch the actual bookmarked chapters. SQL checks URL uniqueness
        // against all sibling chapters; never resolve by number or name.
        // KMK -->
        val chapterIdentity = mutableMapOf<Long, Triple<Long, String, String>>()
        for (ids in allBookmarks.map { it.chapterId }.distinct().chunked(400)) {
            currentCoroutineContext().ensureActive()
            handler.awaitList { chaptersQueries.getPortableBookmarkChapterIdentities(ids) }
                .forEach { row -> chapterIdentity[row._id] = Triple(row.manga_id, row.url, row.scanlator.orEmpty().trim()) }
        }
        val portableBookmarks = allBookmarks.mapNotNull { bm ->
            currentCoroutineContext().ensureActive()
            val m = mangaById[bm.mangaId] ?: return@mapNotNull null
            val (owner, chUrl, scanlator) = chapterIdentity[bm.chapterId] ?: return@mapNotNull null
            if (owner != bm.mangaId || chUrl.isBlank()) return@mapNotNull null
            PortablePageBookmark(
                sourceId = m.source,
                mangaUrl = m.url,
                chapterUrl = chUrl,
                chapterScanlator = scanlator,
                chapterNumber = bm.chapterNumber,
                chapterName = bm.chapterName,
                pageIndex = bm.pageIndex,
                label = bm.label,
                createdAtMillis = bm.createdAtMillis,
            )
        }

        // KMK <--
        val portableBridges = allBridges.mapNotNull { link ->
            val primary = mangaById[link.primaryMangaId] ?: return@mapNotNull null
            val donor = mangaById[link.bridgeMangaId]
            val donorTitle = if (donor != null) {
                if (donor.source != link.bridgeSourceId || donor.url != link.bridgeUrl || link.bridgeUrl.isBlank()) {
                    return@mapNotNull null
                }
                donor.ogTitle
            } else {
                recoveredDonorTitles[link.bridgeMangaId] ?: return@mapNotNull null
            }
            PortableBridgeLink(
                primarySourceId = primary.source,
                primaryUrl = primary.url,
                bridgeSourceId = link.bridgeSourceId,
                bridgeSourceName = link.bridgeSourceName,
                bridgeUrl = link.bridgeUrl,
                bridgeTitle = donorTitle,
                maxBridgedChapter = link.maxBridgedChapter,
                maxReadBridgedChapter = link.maxReadBridgedChapter,
                readChapterNumbers = link.readChapterNumbers,
                readRecords = (
                    link.pendingPortableReads + link.readRecords.map {
                        PortableBridgeRead(it.donorSourceId, it.donorUrl, it.chapterUrl, it.chapterName, it.chapterNumber)
                    }
                    ).distinct(),
            )
        }

        // Older freeze records predate stable source/URL fields. Only recover a
        // legacy identity from the unique live favorite on its recorded frozen shelf.
        val legacyFrozenIds = allFrozen.filter { it.sourceId == null || it.mangaUrl.isNullOrBlank() }
            .map { it.mangaId }.distinct()
        val legacyCategories = mutableMapOf<Long, MutableSet<Long>>()
        for (ids in legacyFrozenIds.chunked(400)) {
            currentCoroutineContext().ensureActive()
            handler.awaitList {
                categoriesQueries.getSyncCategoryIdsByMangaIds(ids)
            }.forEach { row ->
                if (row.category_id > 0L) legacyCategories.getOrPut(row.manga_id) { mutableSetOf() }.add(row.category_id)
            }
        }
        val portableFrozen = allFrozen.mapNotNull { rec ->
            val m = liveById[rec.mangaId]
            if (m == null) {
                count("frozen_owner_missing", 1)
                return@mapNotNull null
            }
            val legacy = rec.sourceId == null || rec.mangaUrl.isNullOrBlank()
            if (!PortableSnapshotPolicy.acceptFrozenIdentity(
                    recordedSource = rec.sourceId,
                    recordedUrl = rec.mangaUrl,
                    actualSource = m.source,
                    actualUrl = m.url,
                    favorite = m.favorite,
                    onRecordedShelf = !legacy || legacyCategories[rec.mangaId] == setOf(rec.frozenCategoryId),
                )
            ) {
                count(if (legacy) "frozen_legacy_unconfirmed" else "frozen_identity_conflict", 1)
                return@mapNotNull null
            }
            val frozenName = portableCategoryName(rec.frozenCategoryId)
            if (frozenName == null) {
                count("frozen_shelf_missing_or_ambiguous", 1)
                return@mapNotNull null
            }
            // Category 0 denotes the implicit default shelf, not a portable named category.
            val originalIds = rec.originalCategoryIds.filterNot { it == Category.UNCATEGORIZED_ID }.distinct()
            val originalNames = originalIds.mapNotNull(::portableCategoryName)
            if (originalNames.size != originalIds.size || rec.frozenCategoryId in originalIds) {
                count("frozen_original_shelf_missing_or_ambiguous", 1)
                return@mapNotNull null
            }
            PortableFrozenRecord(
                sourceId = m.source,
                url = m.url,
                originalCategoryNames = originalNames,
                frozenCategoryName = frozenName,
                lastKnownChapterNumber = rec.lastKnownChapterNumber,
                lastKnownChapterTimestamp = rec.lastKnownChapterTimestamp,
                frozenAtMillis = rec.frozenAtMillis,
            )
        }

        val portableDismissedPairs = parsedDismissedPairs.mapNotNull { (id1, id2) ->
            val m1 = mangaById[id1] ?: return@mapNotNull null
            val m2 = mangaById[id2] ?: return@mapNotNull null
            PortableMangaPair(
                firstSourceId = m1.source,
                firstUrl = m1.url,
                secondSourceId = m2.source,
                secondUrl = m2.url,
            )
        }

        val portableMarathon = marathonIds.mapNotNull { id ->
            val m = mangaById[id] ?: return@mapNotNull null
            PortableMangaRef(sourceId = m.source, url = m.url)
        }
        val bannerEntries = TakimiBannerFilterStore.exportEntriesStrict()
        count("page_bookmarks", allBookmarks.size - portableBookmarks.size)
        count("chapter_bridges", allBridges.size - portableBridges.size)
        count("duplicate_pairs", parsedDismissedPairs.size - portableDismissedPairs.size)
        count("marathon_queue", marathonIds.size - portableMarathon.size)
        // Manual native library backup may preserve the core data and confirmed metadata.
        // Never bind an unconfirmed local ID to another title or delete its original record.
        val unconfirmedFrozenCount = if (allowUnconfirmedFrozen) unresolved.remove("frozen_legacy_unconfirmed") ?: 0 else 0
        PortableSnapshotPolicy.requireCompleteExport(unresolved)

        TakimiPortableTachibkSnapshot(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            app = APP_SIGNATURE,
            exportedAtMillis = System.currentTimeMillis(),
            prefs = buildPrefBundle(preferenceStore, portableOnly = true),
            mangaMeta = entries,
            categoryRules = portableRules,
            pageBookmarks = portableBookmarks,
            bridges = portableBridges,
            frozenRecords = portableFrozen,
            dismissedDuplicatePairs = portableDismissedPairs,
            radarBatchCategoryNames = radarBatchCatNames,
            frozenCategoryName = frozenCatName,
            marathonQueue = portableMarathon,
            bannerEntries = bannerEntries,
            bannerHashes = bannerEntries.map { it.hash },
            unconfirmedFrozenCount = unconfirmedFrozenCount,
        ).also(PortableSnapshotPolicy::validate)
    }

    private suspend fun applyPortableSnapshot(
        snapshot: TakimiPortableTachibkSnapshot,
        seedMangas: List<Manga>,
        preferenceStore: PreferenceStore,
    ): TakimiBackupImportResult = withIOContext {
        PortableSnapshotPolicy.validate(snapshot)
        // KMK --> Resolution warnings can coexist with successfully matched entries. A storage
        // failure instead rejects the whole portable change, without touching native sections.
        val batch = PortableRestoreBatch()
        try {
            applyPortableParts(snapshot, seedMangas, preferenceStore, batch)
        } catch (error: CancellationException) {
            if (!batch.rollback()) error.addSuppressed(IllegalStateException("Portable rollback incomplete"))
            throw error
        } catch (error: Exception) {
            val complete = batch.rollback()
            val rejected = error as? PortableWriteFailure
            val detail = rejected?.message ?: "ошибка записи"
            val message = if (complete) detail else "$detail (ошибка отката)"
            TakimiBackupImportResult(
                success = false,
                message = message,
                schemaVersion = snapshot.schemaVersion,
                restoreFailures = buildMap {
                    put(rejected?.key ?: "portable_storage", rejected?.count ?: 1)
                    if (!complete) put("portable_rollback", 1)
                },
            )
        }
    }

    private class PortableWriteFailure(val key: String, message: String, val count: Int = 1) : Exception(message)

    private suspend fun applyPortableParts(
        snapshot: TakimiPortableTachibkSnapshot,
        seedMangas: List<Manga>,
        preferenceStore: PreferenceStore,
        batch: PortableRestoreBatch,
    ): TakimiBackupImportResult {
        val caller = currentCoroutineContext()
        val pending = (preferenceStore as? AndroidPreferenceStore)?.let(::RestorePreferenceBatch)
        fun reject(key: String, message: String, count: Int = 1): Nothing = throw PortableWriteFailure(key, message, count)
        // KMK <--
        val stats = mutableListOf<String>()
        val warnings = mutableListOf<String>()
        // KMK --> Count by stable keys. The translated text stays on the device.
        val failures = linkedMapOf<String, Int>()
        fun warn(key: String, message: String, count: Int = 1) {
            warnings += message
            failures[key] = (failures[key] ?: 0) + count
        }
        val prefCount = applyPrefs(snapshot.prefs, preferenceStore, skipNonPortable = true, warnings = warnings, staged = pending)
        if (warnings.isNotEmpty()) failures["portable_preferences"] = warnings.size
        // KMK <--
        if (prefCount > 0) stats += "настроек: $prefCount"

        val getManga = Injekt.get<GetManga>()
        // Favorites are not an identity index: a non-favorite duplicate may also exist.
        val ambiguousKeys = HashSet<Pair<Long, String>>(seedMangas.size.coerceAtMost(64))
        suspend fun resolveMangaId(sourceId: Long, url: String): Long? {
            currentCoroutineContext().ensureActive()
            if (url.isBlank()) return null
            val key = sourceId to url
            val matches = getManga.awaitAllExact(url, sourceId)
            if (matches.size > 1) {
                ambiguousKeys += key
                return null
            }
            return matches.singleOrNull()?.takeIf {
                it.id > 0L && it.source == sourceId && it.url == url
            }?.id
        }

        val notesMap = mutableMapOf<String, String>()
        val pinnedSet = mutableSetOf<String>()
        val ratingsMap = mutableMapOf<String, Int>()
        val queriesMap = mutableMapOf<String, String>()
        val presetsMap = mutableMapOf<String, String>()
        val speedsMap = mutableMapOf<String, Float>()
        val scanlatorPins = mutableListOf<ScanlatorPinEntry>()
        val radarIgnoredIds = mutableSetOf<String>()
        val freezeExemptIds = mutableSetOf<Long>()
        val categoryLockedIds = mutableSetOf<Long>()

        var matchedCount = 0
        var unmatchedCount = 0
        val metadataGroups = snapshot.mangaMeta.groupBy { it.sourceId to it.url }
        for ((_, group) in metadataGroups) {
            val item = group.distinct().singleOrNull()
            if (item == null) {
                unmatchedCount += group.size
                continue
            }
            val newId = resolveMangaId(item.sourceId, item.url)
            if (newId == null) {
                unmatchedCount++
                continue
            }
            matchedCount++
            val idStr = newId.toString()
            if (!item.note.isNullOrBlank()) notesMap[idStr] = item.note
            if (item.pinned) pinnedSet += idStr
            if (item.rating != 0) ratingsMap[idStr] = item.rating
            if (!item.radarQuery.isNullOrBlank()) queriesMap[idStr] = item.radarQuery
            if (!item.scanPreset.isNullOrBlank()) presetsMap[idStr] = item.scanPreset
            if (item.autoScrollSpeed != null) speedsMap[idStr] = item.autoScrollSpeed
            if (!item.scanlatorPin.isNullOrBlank()) {
                scanlatorPins += ScanlatorPinEntry(
                    mangaId = newId,
                    scanlator = item.scanlatorPin,
                    isManualPin = item.scanlatorManual,
                )
            }
            if (item.radarIgnored) radarIgnoredIds += idStr
            if (item.freezeExempt) freezeExemptIds += newId
            if (item.categoryManualLocked) categoryLockedIds += newId
        }

        // KMK -->
        if (scanlatorPins.isNotEmpty() && !TakimiScanlatorPinStore.restoreWith(batch) { TakimiScanlatorPinStore.importPinsChecked(scanlatorPins) }) {
            reject("portable_scanlator_pins", "не удалось сохранить закрепления переводчиков")
        }
        if (radarIgnoredIds.isNotEmpty()) {
            val pref = preferenceStore.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, emptySet())
            if (pending?.stage(pref, pref.get() + radarIgnoredIds) != true) {
                reject("portable_radar_ignored", "не удалось сохранить исключения Радара")
            }
        }
        if (freezeExemptIds.isNotEmpty() && !TakimiLibraryAudit.restoreWith(batch) { TakimiLibraryAudit.importExemptIdsChecked(freezeExemptIds) }) {
            reject("portable_freeze_exempt", "не удалось сохранить исключения заморозки")
        }

        // KMK <--
        // Категории: автоправила и пакетный скан Радара по имени категории
        // KMK --> Skip the category query entirely when no selected record depends on it.
        val categories = if (snapshot.categoryRules.isNotEmpty() || snapshot.radarBatchCategoryNames.isNotEmpty() ||
            snapshot.frozenCategoryName.isNotBlank() || snapshot.frozenRecords.isNotEmpty()
        ) {
            Injekt.get<GetCategories>().await().filterNot(Category::isSystemCategory)
        } else {
            emptyList()
        }
        // KMK <--
        val catIdByLowerName = categories.groupBy { it.name.trim().lowercase() }
            .filterKeys { it.isNotBlank() }
            .mapNotNull { (name, matches) -> matches.singleOrNull()?.let { name to it.id } }
            .toMap()

        val remappedRules = snapshot.categoryRules.groupBy { it.categoryName.trim().lowercase() }
            .values.mapNotNull { it.distinct().singleOrNull() }.mapNotNull { item ->
                val newCatId = catIdByLowerName[item.categoryName.trim().lowercase()] ?: return@mapNotNull null
                item.rule.copy(categoryId = newCatId)
            }
        // KMK -->
        if (!TakimiCategoryRuleEngine.restoreWith(batch) { TakimiCategoryRuleEngine.importRules(remappedRules, categoryLockedIds) }) {
            if (remappedRules.isNotEmpty()) reject("portable_rules", "конфликт или ошибка сохранения правил")
            if (categoryLockedIds.isNotEmpty()) reject("portable_manual_locks", "ручные блокировки не сохранены")
        } else if (remappedRules.isNotEmpty()) {
            stats += "правил: ${remappedRules.size}"
        }
        // KMK <--
        if (remappedRules.size != snapshot.categoryRules.size) warn("portable_rules_categories", "не все категории правил найдены однозначно")

        // KMK -->
        if (snapshot.radarBatchCategoryNames.isNotEmpty()) {
            val remappedBatchCatIds = snapshot.radarBatchCategoryNames
                .mapNotNull { catIdByLowerName[it.trim().lowercase()]?.toString() }
                .toSet()
            if (remappedBatchCatIds.size != snapshot.radarBatchCategoryNames.size) {
                warn("portable_radar_categories", "не все категории пакетного Радара сопоставлены")
            } else if (pending?.stage(
                    preferenceStore.getStringSet(SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY, emptySet()),
                    remappedBatchCatIds,
                ) != true
            ) {
                reject("portable_radar_categories", "не удалось сохранить категории пакетного Радара")
            }
        }
        if (snapshot.frozenCategoryName.isNotBlank()) {
            val newFrozenCatId = catIdByLowerName[snapshot.frozenCategoryName.trim().lowercase()]
            if (newFrozenCatId == null) {
                warn("portable_freeze_category", "категория заморозки не сопоставлена")
            } else if (pending?.stage(
                    preferenceStore.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1L),
                    newFrozenCatId,
                ) != true
            ) {
                reject("portable_freeze_category", "не удалось сохранить категорию заморозки")
            }
        }

        // Закладки страниц: только уникальный chapterUrl, одна пакетная запись.
        if (snapshot.pageBookmarks.isNotEmpty()) {
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val byManga = snapshot.pageBookmarks.groupBy { it.sourceId to it.mangaUrl }
            val remappedBookmarks = mutableListOf<PageBookmarkEntry>()
            for ((key, bms) in byManga) {
                val newMangaId = resolveMangaId(key.first, key.second) ?: continue
                val liveManga = getManga.awaitStrict(newMangaId) ?: continue
                if (liveManga.source != key.first || liveManga.url != key.second) continue
                val chapters = getChapters.awaitStrict(newMangaId, applyFilter = false)
                val index = PortableBookmarkPolicy.index(newMangaId, chapters)
                for (bm in bms) {
                    currentCoroutineContext().ensureActive()
                    val ch = index.resolve(bm) ?: continue
                    remappedBookmarks += PageBookmarkEntry(
                        id = "${newMangaId}_${ch.id}_${bm.pageIndex}",
                        mangaId = newMangaId,
                        chapterId = ch.id,
                        chapterNumber = ch.chapterNumber,
                        chapterName = ch.name,
                        pageIndex = bm.pageIndex,
                        label = bm.label.trim().take(80),
                        createdAtMillis = bm.createdAtMillis,
                    )
                }
            }
            if (remappedBookmarks.isNotEmpty()) {
                if (TakimiPageBookmarkStore.restoreWith(batch) { TakimiPageBookmarkStore.importAllChecked(remappedBookmarks) }) {
                    stats += "закладок: ${remappedBookmarks.size}"
                } else {
                    reject("portable_bookmarks", "не удалось сохранить закладки страниц")
                }
            }
            if (remappedBookmarks.size != snapshot.pageBookmarks.size) {
                warn("portable_bookmarks", "сопоставлено закладок ${remappedBookmarks.size} из ${snapshot.pageBookmarks.size}")
            }
        }

        // KMK <--
        // Замороженные тайтлы
        if (snapshot.frozenRecords.isNotEmpty()) {
            val remappedFrozen = snapshot.frozenRecords.mapNotNull { rec ->
                val newMangaId = resolveMangaId(rec.sourceId, rec.url) ?: return@mapNotNull null
                val frozenCatId = catIdByLowerName[rec.frozenCategoryName.trim().lowercase()] ?: return@mapNotNull null
                val origCatIds = rec.originalCategoryNames.mapNotNull { catIdByLowerName[it.trim().lowercase()] }
                if (origCatIds.size != rec.originalCategoryNames.size || frozenCatId in origCatIds) return@mapNotNull null
                val live = getManga.await(newMangaId) ?: return@mapNotNull null
                if (!live.favorite || live.source != rec.sourceId || live.url != rec.url) return@mapNotNull null
                val currentCats = Injekt.get<GetCategories>().await(newMangaId)
                    .filterNot(Category::isSystemCategory).map { it.id }.toSet()
                if (currentCats != setOf(frozenCatId)) return@mapNotNull null
                FrozenMangaRecord(
                    mangaId = newMangaId,
                    originalCategoryIds = origCatIds,
                    frozenCategoryId = frozenCatId,
                    lastKnownChapterNumber = rec.lastKnownChapterNumber,
                    lastKnownChapterTimestamp = rec.lastKnownChapterTimestamp,
                    frozenAtMillis = rec.frozenAtMillis,
                    sourceId = rec.sourceId,
                    mangaUrl = rec.url,
                )
            }
            // KMK -->
            val unmatched = snapshot.frozenRecords.size - remappedFrozen.size
            if (unmatched > 0) warn("portable_frozen_match", "не сопоставлено отметок заморозки — $unmatched", unmatched)
            if (remappedFrozen.isNotEmpty()) {
                val result = TakimiLibraryAudit.restoreWith(batch) { TakimiLibraryAudit.importFrozenRecords(remappedFrozen) }
                if (result.restored > 0) stats += "замороженных: ${result.restored}"
                if (result.conflicts > 0) warn("portable_frozen_conflict", "конфликтов заморозки — ${result.conflicts}", result.conflicts)
                if (result.writeFailed > 0) reject("portable_frozen_write", "не записано отметок заморозки — ${result.writeFailed}", result.writeFailed)
            }
            // KMK <--
        }

        // KMK -->
        // Исключения «Не дубль»
        if (snapshot.dismissedDuplicatePairs.isNotEmpty()) {
            val remappedPairs = snapshot.dismissedDuplicatePairs.mapNotNull { pair ->
                val id1 = resolveMangaId(pair.firstSourceId, pair.firstUrl) ?: return@mapNotNull null
                val id2 = resolveMangaId(pair.secondSourceId, pair.secondUrl) ?: return@mapNotNull null
                if (id1 != id2) id1 to id2 else null
            }
            if (remappedPairs.isNotEmpty()) {
                if (TakimiLibraryAudit.restoreWith(batch) { TakimiLibraryAudit.importDismissedDuplicatePairsChecked(remappedPairs) }) {
                    stats += "не-дублей: ${remappedPairs.size}"
                } else {
                    reject("portable_duplicates", "не удалось сохранить исключения дублей")
                }
            }
            if (remappedPairs.size != snapshot.dismissedDuplicatePairs.size) {
                warn("portable_duplicates", "не все исключения дублей сопоставлены")
            }
        }

        // Очередь «Марафон»
        if (snapshot.marathonQueue.isNotEmpty()) {
            val remappedMarathon = snapshot.marathonQueue.mapNotNull { ref ->
                resolveMangaId(ref.sourceId, ref.url)
            }
            if (remappedMarathon.isNotEmpty()) {
                if (TakimiMarathonStore.restoreWith(batch) { TakimiMarathonStore.importQueueChecked(remappedMarathon) }) {
                    stats += "марафон: ${remappedMarathon.size}"
                } else {
                    reject("portable_marathon", "не удалось сохранить очередь марафона")
                }
            }
            if (remappedMarathon.size != snapshot.marathonQueue.size) {
                warn("portable_marathon", "не все тайтлы марафона сопоставлены")
            }
        }

        // Баннер-фильтр (сохраняем подписи из v3, с фоллбэком на v2 bannerHashes)
        if (snapshot.bannerEntries.isNotEmpty()) {
            if (TakimiBannerFilterStore.restoreWith(batch) { TakimiBannerFilterStore.importEntriesChecked(snapshot.bannerEntries) }) {
                stats += "баннеров: ${snapshot.bannerEntries.size}"
            } else {
                reject("portable_banner", "не удалось сохранить баннер-фильтр")
            }
        } else if (snapshot.bannerHashes.isNotEmpty()) {
            if (TakimiBannerFilterStore.restoreWith(batch) { TakimiBannerFilterStore.importHashesChecked(snapshot.bannerHashes) }) {
                stats += "баннеров: ${snapshot.bannerHashes.size}"
            } else {
                reject("portable_banner", "не удалось сохранить баннер-фильтр")
            }
        }

        // Commit the one preference editor last. Only shadow-donor allocation and
        // bridge registration need a SQLite transaction. Other remapping runs outside it.
        // Мосты глав: привязка по (sourceId, url) + создание теневого донора при необходимости
        var restoredBridges = 0
        suspend fun restoreBridges() {
            val networkToLocal = Injekt.get<NetworkToLocalManga>()
            val registrations = mutableListOf<TakimiChapterBridgeStore.PortableRegistration>()
            fun rejectBridge(): Nothing = reject("portable_bridges", "конфликт или ошибка сохранения мостов")
            for (b in snapshot.bridges) {
                caller.ensureActive()
                val newPrimaryId = resolveMangaId(b.primarySourceId, b.primaryUrl) ?: continue
                val existingDonorId = resolveMangaId(b.bridgeSourceId, b.bridgeUrl)
                val donorKey = b.bridgeSourceId to b.bridgeUrl
                if (donorKey in ambiguousKeys || b.bridgeUrl.isBlank()) continue
                val existing = TakimiChapterBridgeStore.getLinkForPrimary(newPrimaryId)
                if (existing != null && (
                        existing.bridgeMangaId != existingDonorId ||
                            existing.bridgeSourceId != b.bridgeSourceId || existing.bridgeUrl != b.bridgeUrl
                        )
                ) {
                    continue
                }
                val donorId = existingDonorId ?: run {
                    // Recheck true absence before creating a shadow donor.
                    check(getManga.awaitAllExact(b.bridgeUrl, b.bridgeSourceId).isEmpty())
                    networkToLocal.invoke(
                        manga = Manga.create().copy(
                            source = b.bridgeSourceId,
                            url = b.bridgeUrl,
                            ogTitle = b.bridgeTitle,
                        ),
                        updateInfo = false,
                    ).id
                }
                if (newPrimaryId == donorId ||
                    resolveMangaId(b.bridgeSourceId, b.bridgeUrl) != donorId ||
                    resolveMangaId(b.primarySourceId, b.primaryUrl) != newPrimaryId
                ) {
                    rejectBridge()
                }
                val primary = getManga.awaitStrict(newPrimaryId) ?: rejectBridge()
                val donor = getManga.awaitStrict(donorId) ?: rejectBridge()
                if (primary.source != b.primarySourceId || primary.url != b.primaryUrl ||
                    donor.source != b.bridgeSourceId || donor.url != b.bridgeUrl
                ) {
                    rejectBridge()
                }
                registrations += TakimiChapterBridgeStore.PortableRegistration(
                    primary = newPrimaryId,
                    donor = donorId,
                    link = b,
                    expected = existing,
                    createdDonor = existingDonorId == null,
                )
            }
            caller.ensureActive()
            if (!TakimiChapterBridgeStore.restoreLinks(batch, registrations)) rejectBridge()
            restoredBridges = registrations.size
            if (restoredBridges > 0) stats += "мостов: $restoredBridges"
        }

        fun commitSettings() {
            caller.ensureActive()
            restoreMetadata(
                TakimiBackupV2(
                    notes = notesMap,
                    pinnedMangaIds = pinnedSet,
                    ratings = ratingsMap,
                    customRadarQueries = queriesMap,
                    scanPresets = presetsMap,
                    mangaAutoScrollSpeeds = speedsMap,
                ),
                preferenceStore,
                staged = pending,
                changes = batch,
                checkActive = { caller.ensureActive() },
                warn = { code, message -> reject(code, message) },
            )
        }
        if (snapshot.bridges.isEmpty()) {
            commitSettings()
            batch.finish()
        } else {
            // Keep the caller's cancellation checks up to the final write, then wait for the
            // transaction outcome. A late cancellation must not undo a committed donor's link.
            withContext(NonCancellable) {
                Injekt.get<DatabaseHandler>().await(inTransaction = true) {
                    restoreBridges()
                    commitSettings()
                }
                batch.finish()
            }
        }
        if (matchedCount > 0) stats += "тайтлов: $matchedCount"
        // KMK <--

        // Обновляем кэшированные в памяти настройки сразу без перезапуска приложения
        refreshInMemoryPrefs(preferenceStore)

        val baseMsg = if (stats.isEmpty()) {
            "Переносимый конфиг TakimiSU v${snapshot.schemaVersion} восстановлен"
        } else {
            "Восстановлено (${stats.joinToString(", ")})"
        }
        val finalMsg = if (unmatchedCount > 0) {
            "$baseMsg. Не найдено в библиотеке: $unmatchedCount (сначала восстановите .tachibk)"
        } else {
            baseMsg
        }
        if (restoredBridges != snapshot.bridges.size) warn("portable_bridges", "мостов $restoredBridges из ${snapshot.bridges.size}")
        if (unmatchedCount > 0) warn("portable_unmatched", "несопоставленные тайтлы: $unmatchedCount")
        if (ambiguousKeys.isNotEmpty()) warn("portable_ambiguous", "неоднозначные локальные тайтлы: ${ambiguousKeys.size}")
        // KMK --> Standalone imports still report a partial archive as partial.
        if (snapshot.unconfirmedFrozenCount > 0) {
            warnings += "в исходной копии не сопоставлено записей заморозки: ${snapshot.unconfirmedFrozenCount}"
        }
        // KMK <--
        return TakimiBackupImportResult(
            success = warnings.isEmpty(),
            message = if (warnings.isEmpty()) finalMsg else "Частичное восстановление: $finalMsg; ${warnings.joinToString("; ")}",
            schemaVersion = snapshot.schemaVersion,
            matchedMangaCount = matchedCount,
            unmatchedMangaCount = unmatchedCount,
            // KMK -->
            restoreFailures = failures,
            // KMK <--
        )
    }

    // KMK -->
    private fun restoreMetadata(
        data: TakimiBackupV2,
        store: PreferenceStore,
        staged: RestorePreferenceBatch? = null,
        changes: PortableRestoreBatch? = null,
        checkActive: () -> Unit = {},
        warn: (String, String) -> Unit,
    ): Boolean {
        if ((staged == null || staged.size == 0) && data.notes.isEmpty() && data.pinnedMangaIds.isEmpty() && data.ratings.isEmpty() &&
            data.customRadarQueries.isEmpty() && data.scanPresets.isEmpty() && data.mangaAutoScrollSpeeds.isEmpty()
        ) {
            return true
        }
        val current = adapters
        fun failed(key: String, name: String): Boolean {
            warn(key, "не удалось сохранить метаданные тайтлов ($name)")
            return false
        }
        fun stageAndCommit(): Boolean {
            if (store !is AndroidPreferenceStore) return failed("portable_metadata_store", "хранилище")
            val batch = staged ?: RestorePreferenceBatch(store)
            try {
                checkActive()
                if (data.notes.isNotEmpty() && !current.importNotes(data.notes, batch)) {
                    return failed("portable_notes", "заметки")
                }
                if (data.pinnedMangaIds.isNotEmpty() && !current.importPinnedIds(data.pinnedMangaIds, batch)) {
                    return failed("portable_pins", "закрепления")
                }
                if (data.ratings.isNotEmpty() && !current.importRatings(data.ratings, batch)) {
                    return failed("portable_ratings", "оценки")
                }
                if (data.customRadarQueries.isNotEmpty() && !current.importRadarQueries(data.customRadarQueries, batch)) {
                    return failed("portable_radar_queries", "запросы Радара")
                }
                if (data.scanPresets.isNotEmpty() && !current.importScanPresets(data.scanPresets, batch)) {
                    return failed("portable_scan_presets", "пресеты сканов")
                }
                if (data.mangaAutoScrollSpeeds.isNotEmpty() && !current.importAutoScrollSpeeds(data.mangaAutoScrollSpeeds, batch)) {
                    return failed("portable_auto_scroll", "скорости автопрокрутки")
                }
                checkActive()
                if (batch.commit()) {
                    // A failed SQLite COMMIT must not leave the editor's values or caches behind.
                    changes?.onRollback {
                        MangaNotesStore.withRestoreLock {
                            TakimiMetadataStore.withRestoreLock {
                                TakimiScanEnhancer.withRestoreLock {
                                    val undone = batch.undoOwnChanges()
                                    MangaNotesStore.reloadAfterRollback(store)
                                    TakimiMetadataStore.reloadAfterRollback(store)
                                    TakimiScanEnhancer.reloadPrefsFromStore(store)
                                    undone
                                }
                            }
                        }
                    }
                    return true
                }
            } catch (e: PortableWriteFailure) {
                throw e
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The calling import handles rollback and reports the storage failure.
            }
            return if (batch.rollbackFailed) {
                failed("portable_metadata_rollback", "ошибка отката")
            } else {
                failed("portable_metadata_commit", "ошибка записи")
            }
        }
        // Same order on both import paths. No suspending work under these locks.
        return MangaNotesStore.withRestoreLock {
            TakimiMetadataStore.withRestoreLock {
                TakimiScanEnhancer.withRestoreLock { stageAndCommit() }
            }
        }
    }
    // KMK <--

    private fun applyPrefs(
        prefs: TakimiPrefBundle,
        preferenceStore: PreferenceStore,
        skipNonPortable: Boolean,
        warnings: MutableList<String>,
        // KMK -->
        staged: RestorePreferenceBatch? = null,
        // KMK <--
    ): Int {
        val registeredTypes = synchronized(prefRegistryLock) {
            buildMap<String, String> {
                booleanKeys.keys.forEach { put(it, "boolean") }
                intKeys.keys.forEach { put(it, "int") }
                floatKeys.keys.forEach { put(it, "float") }
                stringKeys.keys.forEach { put(it, "string") }
                stringSetKeys.keys.forEach { put(it, "set") }
            }
        }
        // KMK --> Preference bundles also use one editor, so a disk failure cannot leave a prefix applied.
        val batch = staged ?: (preferenceStore as? AndroidPreferenceStore)?.let(::RestorePreferenceBatch)
        // KMK <--
        val liveValues = preferenceStore.getAll()
        var prefCount = 0
        var rejected = 0
        var failed = 0
        fun <T> apply(key: String, value: T, type: String, getPreference: () -> Preference<T>) {
            // Reserved transient payload must never be restored as an ordinary preference.
            if (key == PORTABLE_SNAPSHOT_PREF_KEY || (skipNonPortable && key in NON_PORTABLE_PREF_KEYS)) return
            if (registeredTypes[key] != type || !PortableSnapshotPolicy.acceptSettingValue(key, value)) {
                rejected++
                return
            }
            val live = liveValues[key]
            if (live != null && when (type) {
                    "boolean" -> live !is Boolean
                    "int" -> live !is Int
                    "float" -> live !is Float
                    "string" -> live !is String
                    "set" -> live !is Set<*> || live.any { it !is String }
                    else -> true
                }
            ) {
                rejected++
                return
            }
            if (batch?.stage(getPreference(), value) == true) prefCount++ else failed++
        }
        prefs.booleans.forEach { (k, v) -> apply(k, v, "boolean") { preferenceStore.getBoolean(k, v) } }
        prefs.ints.forEach { (k, v) -> apply(k, v, "int") { preferenceStore.getInt(k, v) } }
        prefs.floats.forEach { (k, v) -> apply(k, v, "float") { preferenceStore.getFloat(k, v) } }
        // KMK --> Resolve the legacy shelf alias before staging the current key exactly once.
        val legacyShelves = prefs.strings[SourceRadar.SMART_SHELVES_BACKUP_KEY].orEmpty()
        val strings = if (prefs.strings[SMART_SHELVES_JSON_PREF_KEY].isNullOrBlank() && legacyShelves.isNotBlank()) {
            prefs.strings + (SMART_SHELVES_JSON_PREF_KEY to legacyShelves)
        } else {
            prefs.strings
        }
        strings.forEach { (k, v) -> apply(k, v, "string") { preferenceStore.getString(k, v) } }
        prefs.stringSets.forEach { (k, v) -> apply(k, v, "set") { preferenceStore.getStringSet(k, v) } }
        if (staged == null && batch != null && prefCount > 0) {
            val saved = try {
                batch.commit()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            if (!saved) {
                failed += prefCount
                prefCount = 0
                if (batch.rollbackFailed) warnings += "не удалось откатить настройки"
            }
        }
        // KMK <--
        if (rejected > 0) warnings += "несовместимых или неизвестных настроек: $rejected"
        if (failed > 0) warnings += "не удалось записать настроек: $failed"
        return prefCount
    }

    private fun refreshInMemoryPrefs(preferenceStore: PreferenceStore) {
        runCatching { TakimiScanEnhancer.reloadPrefsFromStore(preferenceStore) }
        runCatching { TakimiTextCruiseControl.reloadFromStore(preferenceStore) }
    }

    // =========================================================================
    // Legacy v2 / v1 синхронный API (обратная совместимость)
    // =========================================================================

    fun exportToJson(preferenceStore: PreferenceStore = Injekt.get()): String {
        val prefBundle = buildPrefBundle(preferenceStore, portableOnly = false)
        val currentAdapters = adapters
        val payload = TakimiBackupV2(
            schemaVersion = 2,
            app = APP_SIGNATURE,
            exportedAtMillis = System.currentTimeMillis(),
            prefs = prefBundle,
            notes = currentAdapters.exportNotes(preferenceStore),
            pinnedMangaIds = currentAdapters.exportPinnedIds(preferenceStore),
            ratings = currentAdapters.exportRatings(preferenceStore),
            customRadarQueries = currentAdapters.exportRadarQueries(preferenceStore),
            scanPresets = currentAdapters.exportScanPresets(preferenceStore),
            mangaAutoScrollSpeeds = currentAdapters.exportAutoScrollSpeeds(preferenceStore),
            chapterBridges = TakimiChapterBridgeStore.exportLinksStrict(),
            scanlatorPins = TakimiScanlatorPinStore.exportPinsStrict(),
        )
        return prettyJson.encodeToString(payload)
    }

    fun importFromJson(
        rawJson: String,
        preferenceStore: PreferenceStore = Injekt.get(),
    ): TakimiBackupImportResult {
        val trimmed = rawJson.trim()
        if (!trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return TakimiBackupImportResult(false, "Файл не содержит корректный JSON-объект")
        }

        val root = runCatching {
            parseJson.parseToJsonElement(trimmed) as? JsonObject
        }.getOrNull() ?: return TakimiBackupImportResult(false, "Не удалось разобрать JSON конфига")

        val schemaVersion = try {
            PortableSnapshotPolicy.validateApp(root)
            PortableSnapshotPolicy.schemaVersion(root)
        } catch (_: IllegalArgumentException) {
            return TakimiBackupImportResult(false, "Некорректный или несовместимый заголовок бэкапа")
        }

        if (schemaVersion >= 2) {
            if (schemaVersion != 2 || PortableEnvelope.hasPortableFields(root)) {
                return TakimiBackupImportResult(false, "Для этого формата нужен переносимый импорт")
            }
            val parsed = runCatching {
                parseJson.decodeFromJsonElement<TakimiBackupV2>(root).also { PortableSnapshotPolicy.validatePrefs(it.prefs) }
            }.getOrElse {
                return TakimiBackupImportResult(false, "Повреждённый бэкап v$schemaVersion")
            }
            return applyV2Backup(parsed, preferenceStore)
        }

        val hasKnownV1Keys = listOf(
            "autoScan",
            "showBadge",
            "notes",
            "ratings",
            "pinnedIds",
            "mangaNotes",
            "mangaRatings",
            "pinnedMangaIds",
            "smartShelvesJson",
            "mangaAutoScrollSpeeds",
            "ignoredMangaIds",
            "ignoredSourceIds",
            "customRadarQueries",
            "scanPresets",
            "priorityRadarSources",
        ).any { it in root }

        if (!hasKnownV1Keys) {
            return TakimiBackupImportResult(false, "JSON не похож на конфиг TakimiSU")
        }

        val legacyImporter = adapters.importLegacyV1
        if (legacyImporter != null) {
            val ok = try {
                legacyImporter(trimmed, preferenceStore)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            }
            // The v1 importer already restores the current shelf key. Never overwrite it
            // from a stale pre-existing legacy key.
            refreshInMemoryPrefs(preferenceStore)
            return if (ok) {
                TakimiBackupImportResult(true, "Конфиг v1 восстановлен по локальным ID. Подходит только для исходной базы.", schemaVersion = 1)
            } else {
                TakimiBackupImportResult(false, "Конфиг v1 не восстановлен полностью; часть данных могла быть применена.", schemaVersion = 1)
            }
        }

        return TakimiBackupImportResult(false, "Импорт старого формата v1 не подключён", schemaVersion = 1)
    }

    private fun applyV2Backup(
        backup: TakimiBackupV2,
        preferenceStore: PreferenceStore,
    ): TakimiBackupImportResult {
        val stats = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        val prefCount = applyPrefs(backup.prefs, preferenceStore, skipNonPortable = false, warnings = warnings)
        if (prefCount > 0) stats += "настроек: $prefCount"

        // KMK --> Local-ID v2 uses the same transaction as remapped v2/v3 metadata.
        if (restoreMetadata(backup, preferenceStore, warn = { _, message -> warnings += message })) {
            if (backup.notes.isNotEmpty()) stats += "заметок: ${backup.notes.size}"
            if (backup.pinnedMangaIds.isNotEmpty()) stats += "закрепов: ${backup.pinnedMangaIds.size}"
            if (backup.ratings.isNotEmpty()) stats += "оценок: ${backup.ratings.size}"
            if (backup.scanPresets.isNotEmpty()) stats += "пресетов сканов: ${backup.scanPresets.size}"
        }
        // KMK <--
        if (backup.chapterBridges.isNotEmpty()) {
            if (!TakimiChapterBridgeStore.importLinks(backup.chapterBridges)) {
                refreshInMemoryPrefs(preferenceStore)
                return TakimiBackupImportResult(false, "Конфиг восстановлен частично: конфликт или ошибка сохранения мостов", schemaVersion = backup.schemaVersion)
            }
            stats += "мостов: ${backup.chapterBridges.size}"
        }
        if (backup.scanlatorPins.isNotEmpty()) {
            if (!TakimiScanlatorPinStore.importPinsChecked(backup.scanlatorPins)) {
                refreshInMemoryPrefs(preferenceStore)
                return TakimiBackupImportResult(false, "Конфиг восстановлен частично: не удалось сохранить закрепления переводчиков", schemaVersion = backup.schemaVersion)
            }
            stats += "переводчиков: ${backup.scanlatorPins.size}"
        }

        refreshInMemoryPrefs(preferenceStore)

        val summary = if (stats.isEmpty()) {
            "Конфиг TakimiSU v${backup.schemaVersion} восстановлен"
        } else {
            "Восстановлено (${stats.joinToString(", ")})"
        }
        return TakimiBackupImportResult(
            success = warnings.isEmpty(),
            message = if (warnings.isEmpty()) summary else "Частичное восстановление: ${warnings.joinToString("; ")}",
            schemaVersion = backup.schemaVersion,
        )
    }
}
