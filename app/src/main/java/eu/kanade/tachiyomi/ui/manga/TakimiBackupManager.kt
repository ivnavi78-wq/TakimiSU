package eu.kanade.tachiyomi.ui.manga

import eu.kanade.tachiyomi.ui.library.CategoryAutoRule
import eu.kanade.tachiyomi.ui.library.FrozenMangaRecord
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiPageBookmarkStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.model.Category
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import kotlin.math.abs
import kotlinx.serialization.decodeFromString
import tachiyomi.domain.manga.model.Manga
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import tachiyomi.core.common.preference.PreferenceStore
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
    val schemaVersion: Int = TakimiBackupManager.CURRENT_SCHEMA_VERSION,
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
 * В v2.0 заполняется одним блоком при старте приложения / из SettingsTakimiScreen.
 */
data class TakimiBackupAdapters(
    val exportNotes: (PreferenceStore) -> Map<String, String> = { emptyMap() },
    val importNotes: (Map<String, String>, PreferenceStore) -> Unit = { _, _ -> },
    val exportPinnedIds: (PreferenceStore) -> Set<String> = { emptySet() },
    val importPinnedIds: (Set<String>, PreferenceStore) -> Unit = { _, _ -> },
    val exportRatings: (PreferenceStore) -> Map<String, Int> = { emptyMap() },
    val importRatings: (Map<String, Int>, PreferenceStore) -> Unit = { _, _ -> },
    val exportRadarQueries: (PreferenceStore) -> Map<String, String> = { emptyMap() },
    val importRadarQueries: (Map<String, String>, PreferenceStore) -> Unit = { _, _ -> },
    val exportScanPresets: (PreferenceStore) -> Map<String, String> = { emptyMap() },
    val importScanPresets: (Map<String, String>, PreferenceStore) -> Unit = { _, _ -> },
    val exportAutoScrollSpeeds: (PreferenceStore) -> Map<String, Float> = { emptyMap() },
    val importAutoScrollSpeeds: (Map<String, Float>, PreferenceStore) -> Unit = { _, _ -> },
    val importLegacyV1: ((String, PreferenceStore) -> Boolean)? = null,
)

data class TakimiBackupImportResult(
    val success: Boolean,
    val message: String,
    val schemaVersion: Int = 0,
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
    val chapterNumber: Double,
    val chapterName: String = "",
    val pageIndex: Int,
    val label: String = "",
    val createdAtMillis: Long = System.currentTimeMillis(),
)

@Serializable
data class PortableBridgeLink(
    val primarySourceId: Long,
    val primaryUrl: String,
    val bridgeSourceId: Long,
    val bridgeSourceName: String,
    val bridgeUrl: String,
    val maxBridgedChapter: Double,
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
    val bannerHashes: List<Long> = emptyList(),
)

object TakimiBackupManager {
    const val CURRENT_SCHEMA_VERSION = 2
    const val APP_SIGNATURE = "TakimiSU"
    const val PORTABLE_SNAPSHOT_PREF_KEY = "takimisu_portable_tachibk_v2"

    private val prettyJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val parseJson = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    // Реестры ключей PreferenceStore, которые входят в бэкап (кэши и health сюда не попадают)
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
        booleanKeys.putAll(booleans)
        intKeys.putAll(ints)
        floatKeys.putAll(floats)
        stringKeys.putAll(strings)
        stringSetKeys.putAll(stringSets)
    }

    fun exportToJson(preferenceStore: PreferenceStore = Injekt.get()): String {
        val prefBundle = TakimiPrefBundle(
            booleans = booleanKeys.mapValues { (k, def) -> preferenceStore.getBoolean(k, def).get() },
            ints = intKeys.mapValues { (k, def) -> preferenceStore.getInt(k, def).get() },
            floats = floatKeys.mapValues { (k, def) -> preferenceStore.getFloat(k, def).get() },
            strings = stringKeys.mapValues { (k, def) -> preferenceStore.getString(k, def).get() },
            stringSets = stringSetKeys.mapValues { (k, def) -> preferenceStore.getStringSet(k, def).get() },
        )

        val currentAdapters = adapters
        val payload = TakimiBackupV2(
            schemaVersion = CURRENT_SCHEMA_VERSION,
            app = APP_SIGNATURE,
            exportedAtMillis = System.currentTimeMillis(),
            prefs = prefBundle,
            notes = currentAdapters.exportNotes(preferenceStore),
            pinnedMangaIds = currentAdapters.exportPinnedIds(preferenceStore),
            ratings = currentAdapters.exportRatings(preferenceStore),
            customRadarQueries = currentAdapters.exportRadarQueries(preferenceStore),
            scanPresets = currentAdapters.exportScanPresets(preferenceStore),
            mangaAutoScrollSpeeds = currentAdapters.exportAutoScrollSpeeds(preferenceStore),
            chapterBridges = TakimiChapterBridgeStore.exportLinks(),
            scanlatorPins = TakimiScanlatorPinStore.exportPins(),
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

        val schemaVersion = root["schemaVersion"]?.jsonPrimitive?.intOrNull ?: 1
        val appTag = root["app"]?.jsonPrimitive?.content

        // Ветка v2+
        if (schemaVersion >= 2) {
            if (appTag != null && appTag != APP_SIGNATURE) {
                return TakimiBackupImportResult(false, "Конфиг принадлежит другому приложению ($appTag)")
            }
            val parsed = runCatching {
                parseJson.decodeFromJsonElement<TakimiBackupV2>(root)
            }.getOrElse { err ->
                return TakimiBackupImportResult(false, "Повреждённый бэкап v$schemaVersion: ${err.message}")
            }
            return applyV2Backup(parsed, preferenceStore)
        }

        // Ветка обратной совместимости с бэкапами v1.x (из SourceRadar)
        val hasKnownV1Keys = listOf(
            "autoScan",
            "showBadge",
            "notes",
            "ratings",
            "pinnedIds",
            "customRadarQueries",
            "scanPresets",
            "priorityRadarSources",
        ).any { it in root }

        if (!hasKnownV1Keys) {
            return TakimiBackupImportResult(false, "JSON не похож на конфиг TakimiSU")
        }

        val legacyImporter = adapters.importLegacyV1
        if (legacyImporter != null) {
            val ok = runCatching { legacyImporter(trimmed, preferenceStore) }.getOrDefault(false)
            return if (ok) {
                TakimiBackupImportResult(true, "Конфиг старого формата (v1) успешно восстановлен", schemaVersion = 1)
            } else {
                TakimiBackupImportResult(false, "Ошибка восстановления конфига v1", schemaVersion = 1)
            }
        }

        return TakimiBackupImportResult(false, "Импорт старого формата v1 не подключён", schemaVersion = 1)
    }

    private fun applyV2Backup(
        backup: TakimiBackupV2,
        preferenceStore: PreferenceStore,
    ): TakimiBackupImportResult {
        val stats = mutableListOf<String>()

        // Применяем только ключи с префиксом takimisu_, чтобы не затронуть ядро Komikku
        var prefCount = 0
        backup.prefs.booleans.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) {
                preferenceStore.getBoolean(k, v).set(v)
                prefCount++
            }
        }
        backup.prefs.ints.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) {
                preferenceStore.getInt(k, v).set(v)
                prefCount++
            }
        }
        backup.prefs.floats.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) {
                preferenceStore.getFloat(k, v).set(v)
                prefCount++
            }
        }
        backup.prefs.strings.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) {
                preferenceStore.getString(k, v).set(v)
                prefCount++
            }
        }
        backup.prefs.stringSets.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) {
                preferenceStore.getStringSet(k, v).set(v)
                prefCount++
            }
        }
        if (prefCount > 0) stats += "настроек: $prefCount"

        val currentAdapters = adapters
        if (backup.notes.isNotEmpty()) {
            currentAdapters.importNotes(backup.notes, preferenceStore)
            stats += "заметок: ${backup.notes.size}"
        }
        if (backup.pinnedMangaIds.isNotEmpty()) {
            currentAdapters.importPinnedIds(backup.pinnedMangaIds, preferenceStore)
            stats += "закрепов: ${backup.pinnedMangaIds.size}"
        }
        if (backup.ratings.isNotEmpty()) {
            currentAdapters.importRatings(backup.ratings, preferenceStore)
            stats += "оценок: ${backup.ratings.size}"
        }
        if (backup.customRadarQueries.isNotEmpty()) {
            currentAdapters.importRadarQueries(backup.customRadarQueries, preferenceStore)
        }
        if (backup.scanPresets.isNotEmpty()) {
            currentAdapters.importScanPresets(backup.scanPresets, preferenceStore)
            stats += "пресетов сканов: ${backup.scanPresets.size}"
        }
        if (backup.mangaAutoScrollSpeeds.isNotEmpty()) {
            currentAdapters.importAutoScrollSpeeds(backup.mangaAutoScrollSpeeds, preferenceStore)
        }
        if (backup.chapterBridges.isNotEmpty()) {
            TakimiChapterBridgeStore.importLinks(backup.chapterBridges)
            stats += "мостов: ${backup.chapterBridges.size}"
        }
        if (backup.scanlatorPins.isNotEmpty()) {
            TakimiScanlatorPinStore.importPins(backup.scanlatorPins)
            stats += "переводчиков: ${backup.scanlatorPins.size}"
        }

        val summary = if (stats.isEmpty()) {
            "Конфиг TakimiSU v${backup.schemaVersion} восстановлен"
        } else {
            "Восстановлено (${stats.joinToString(", ")})"
        }
        return TakimiBackupImportResult(true, summary, schemaVersion = backup.schemaVersion)
    }

    private val compactJson = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private fun buildPrefBundle(preferenceStore: PreferenceStore): TakimiPrefBundle {
        return TakimiPrefBundle(
            booleans = booleanKeys.mapValues { (k, def) -> preferenceStore.getBoolean(k, def).get() },
            ints = intKeys.mapValues { (k, def) -> preferenceStore.getInt(k, def).get() },
            floats = floatKeys.mapValues { (k, def) -> preferenceStore.getFloat(k, def).get() },
            strings = stringKeys.mapValues { (k, def) -> preferenceStore.getString(k, def).get() },
            stringSets = stringSetKeys.mapValues { (k, def) -> preferenceStore.getStringSet(k, def).get() },
        )
    }

    suspend fun preparePortableSnapshotForTachibk(
        mangas: List<Manga>,
        preferenceStore: PreferenceStore = Injekt.get(),
    ) {
        runCatching {
            val currentAdapters = adapters
            val notes = currentAdapters.exportNotes(preferenceStore)
            val pinned = currentAdapters.exportPinnedIds(preferenceStore)
            val ratings = currentAdapters.exportRatings(preferenceStore)
            val queries = currentAdapters.exportRadarQueries(preferenceStore)
            val presets = currentAdapters.exportScanPresets(preferenceStore)
            val speeds = currentAdapters.exportAutoScrollSpeeds(preferenceStore)
            val scanlators = TakimiScanlatorPinStore.exportPins().associateBy { it.mangaId }

            val distinctMangas = mangas.distinctBy { it.id }
            val mangaById = distinctMangas.associateBy { it.id }

            val entries = distinctMangas.mapNotNull { manga ->
                val idStr = manga.id.toString()
                val note = notes[idStr]
                val isPinned = idStr in pinned
                val rating = ratings[idStr] ?: 0
                val query = queries[idStr]
                val preset = presets[idStr]
                val speed = speeds[idStr]
                val scPin = scanlators[manga.id]

                val hasMeta = !note.isNullOrBlank() ||
                    isPinned ||
                    rating > 0 ||
                    !query.isNullOrBlank() ||
                    !preset.isNullOrBlank() ||
                    speed != null ||
                    scPin != null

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
                    )
                }
            }

            val categories = runCatching { Injekt.get<GetCategories>().await() }
                .getOrDefault(emptyList())
                .filterNot(Category::isSystemCategory)
            val catNameById = categories.associate { it.id to it.name }

            val portableRules = TakimiCategoryRuleEngine.rulesByCategoryId.value.values.mapNotNull { rule ->
                val name = catNameById[rule.categoryId] ?: return@mapNotNull null
                PortableCategoryRule(categoryName = name, rule = rule)
            }

            val portableBookmarks = TakimiPageBookmarkStore.exportAll().mapNotNull { bm ->
                val m = mangaById[bm.mangaId] ?: return@mapNotNull null
                PortablePageBookmark(
                    sourceId = m.source,
                    mangaUrl = m.url,
                    chapterNumber = bm.chapterNumber,
                    chapterName = bm.chapterName,
                    pageIndex = bm.pageIndex,
                    label = bm.label,
                    createdAtMillis = bm.createdAtMillis,
                )
            }

            val portableBridges = TakimiChapterBridgeStore.linksByPrimary.value.values.mapNotNull { link ->
                val m = mangaById[link.primaryMangaId] ?: return@mapNotNull null
                PortableBridgeLink(
                    primarySourceId = m.source,
                    primaryUrl = m.url,
                    bridgeSourceId = link.bridgeSourceId,
                    bridgeSourceName = link.bridgeSourceName,
                    bridgeUrl = link.bridgeUrl,
                    maxBridgedChapter = link.maxBridgedChapter,
                )
            }

            val portableFrozen = TakimiLibraryAudit.exportFrozenRecords().mapNotNull { rec ->
                val m = mangaById[rec.mangaId] ?: return@mapNotNull null
                PortableFrozenRecord(
                    sourceId = m.source,
                    url = m.url,
                    originalCategoryNames = rec.originalCategoryIds.mapNotNull { catNameById[it] },
                    frozenCategoryName = catNameById[rec.frozenCategoryId] ?: TakimiLibraryAudit.DEFAULT_FROZEN_CATEGORY_NAME,
                    lastKnownChapterNumber = rec.lastKnownChapterNumber,
                    lastKnownChapterTimestamp = rec.lastKnownChapterTimestamp,
                    frozenAtMillis = rec.frozenAtMillis,
                )
            }

            val snapshot = TakimiPortableTachibkSnapshot(
                schemaVersion = CURRENT_SCHEMA_VERSION,
                app = APP_SIGNATURE,
                exportedAtMillis = System.currentTimeMillis(),
                prefs = buildPrefBundle(preferenceStore),
                mangaMeta = entries,
                categoryRules = portableRules,
                pageBookmarks = portableBookmarks,
                bridges = portableBridges,
                frozenRecords = portableFrozen,
                bannerHashes = TakimiBannerFilterStore.exportHashes(),
            )
            val payload = compactJson.encodeToString(snapshot)
            preferenceStore.getString(PORTABLE_SNAPSHOT_PREF_KEY, "").set(payload)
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
        val raw = preferenceStore.getString(PORTABLE_SNAPSHOT_PREF_KEY, "").get().trim()
        if (raw.isBlank()) return 0

        val snapshot = runCatching {
            parseJson.decodeFromString<TakimiPortableTachibkSnapshot>(raw)
        }.getOrNull() ?: run {
            clearPortableSnapshotPref(preferenceStore)
            return 0
        }

        snapshot.prefs.booleans.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) preferenceStore.getBoolean(k, v).set(v)
        }
        snapshot.prefs.ints.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) preferenceStore.getInt(k, v).set(v)
        }
        snapshot.prefs.floats.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) preferenceStore.getFloat(k, v).set(v)
        }
        snapshot.prefs.strings.forEach { (k, v) ->
            if (k.startsWith("takimisu_") && k != PORTABLE_SNAPSHOT_PREF_KEY) {
                preferenceStore.getString(k, v).set(v)
            }
        }
        snapshot.prefs.stringSets.forEach { (k, v) ->
            if (k.startsWith("takimisu_")) preferenceStore.getStringSet(k, v).set(v)
        }

        val idByKey = restoredMangas.associate { (it.source to it.url) to it.id }

        val notesMap = mutableMapOf<String, String>()
        val pinnedSet = mutableSetOf<String>()
        val ratingsMap = mutableMapOf<String, Int>()
        val queriesMap = mutableMapOf<String, String>()
        val presetsMap = mutableMapOf<String, String>()
        val speedsMap = mutableMapOf<String, Float>()
        val scanlatorPins = mutableListOf<ScanlatorPinEntry>()

        var matchedCount = 0
        snapshot.mangaMeta.forEach { item ->
            val newId = idByKey[item.sourceId to item.url] ?: return@forEach
            matchedCount++
            val idStr = newId.toString()
            if (!item.note.isNullOrBlank()) notesMap[idStr] = item.note
            if (item.pinned) pinnedSet += idStr
            if (item.rating in 1..10) ratingsMap[idStr] = item.rating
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
        }

        val currentAdapters = adapters
        if (notesMap.isNotEmpty()) currentAdapters.importNotes(notesMap, preferenceStore)
        if (pinnedSet.isNotEmpty()) currentAdapters.importPinnedIds(pinnedSet, preferenceStore)
        if (ratingsMap.isNotEmpty()) currentAdapters.importRatings(ratingsMap, preferenceStore)
        if (queriesMap.isNotEmpty()) currentAdapters.importRadarQueries(queriesMap, preferenceStore)
        if (presetsMap.isNotEmpty()) currentAdapters.importScanPresets(presetsMap, preferenceStore)
        if (speedsMap.isNotEmpty()) currentAdapters.importAutoScrollSpeeds(speedsMap, preferenceStore)
        if (scanlatorPins.isNotEmpty()) TakimiScanlatorPinStore.importPins(scanlatorPins)

        // Restore category auto-rules matched by category name
        val categories = runCatching { Injekt.get<GetCategories>().await() }
            .getOrDefault(emptyList())
            .filterNot(Category::isSystemCategory)
        val catIdByLowerName = categories.associate { it.name.trim().lowercase() to it.id }

        snapshot.categoryRules.forEach { item ->
            val newCatId = catIdByLowerName[item.categoryName.trim().lowercase()] ?: return@forEach
            TakimiCategoryRuleEngine.saveRule(item.rule.copy(categoryId = newCatId))
        }

        // Restore page bookmarks matched by (sourceId, url) and chapter number/name
        if (snapshot.pageBookmarks.isNotEmpty()) {
            val getChapters = Injekt.get<GetChaptersByMangaId>()
            val byManga = snapshot.pageBookmarks.groupBy { it.sourceId to it.mangaUrl }
            for ((key, bms) in byManga) {
                val newMangaId = idByKey[key] ?: continue
                val chapters = runCatching { getChapters.await(newMangaId, applyFilter = false) }.getOrDefault(emptyList())
                if (chapters.isEmpty()) continue
                for (bm in bms) {
                    val ch = chapters.firstOrNull { bm.chapterNumber >= 0.0 && abs(it.chapterNumber - bm.chapterNumber) < 0.001 }
                        ?: chapters.firstOrNull { bm.chapterName.isNotBlank() && it.name.equals(bm.chapterName, ignoreCase = true) }
                        ?: continue
                    TakimiPageBookmarkStore.addOrUpdate(
                        mangaId = newMangaId,
                        chapterId = ch.id,
                        chapterNumber = ch.chapterNumber,
                        chapterName = ch.name,
                        pageIndex = bm.pageIndex,
                        label = bm.label,
                    )
                }
            }
        }

        // Restore active Chapter Bridges
        if (snapshot.bridges.isNotEmpty()) {
            val networkToLocal = Injekt.get<NetworkToLocalManga>()
            for (b in snapshot.bridges) {
                val newPrimaryId = idByKey[b.primarySourceId to b.primaryUrl] ?: continue
                val donorId = idByKey[b.bridgeSourceId to b.bridgeUrl] ?: runCatching {
                    networkToLocal.invoke(
                        manga = Manga.create().copy(
                            source = b.bridgeSourceId,
                            url = b.bridgeUrl,
                        ),
                        updateInfo = false,
                    ).id
                }.getOrNull() ?: continue
                TakimiChapterBridgeStore.registerBridge(
                    primaryMangaId = newPrimaryId,
                    bridgeMangaId = donorId,
                    bridgeSourceId = b.bridgeSourceId,
                    bridgeSourceName = b.bridgeSourceName,
                    bridgeUrl = b.bridgeUrl,
                    initialReadChapter = b.maxBridgedChapter,
                )
            }
        }

        // Restore frozen records remapped by manga and category names
        if (snapshot.frozenRecords.isNotEmpty()) {
            val remappedFrozen = snapshot.frozenRecords.mapNotNull { rec ->
                val newMangaId = idByKey[rec.sourceId to rec.url] ?: return@mapNotNull null
                val frozenCatId = catIdByLowerName[rec.frozenCategoryName.trim().lowercase()] ?: return@mapNotNull null
                val origCatIds = rec.originalCategoryNames.mapNotNull { catIdByLowerName[it.trim().lowercase()] }
                FrozenMangaRecord(
                    mangaId = newMangaId,
                    originalCategoryIds = origCatIds,
                    frozenCategoryId = frozenCatId,
                    lastKnownChapterNumber = rec.lastKnownChapterNumber,
                    lastKnownChapterTimestamp = rec.lastKnownChapterTimestamp,
                    frozenAtMillis = rec.frozenAtMillis,
                )
            }
            if (remappedFrozen.isNotEmpty()) {
                TakimiLibraryAudit.importFrozenRecords(remappedFrozen)
            }
        }

        // Restore dHash banner filter list
        if (snapshot.bannerHashes.isNotEmpty()) {
            TakimiBannerFilterStore.importHashes(snapshot.bannerHashes)
        }

        clearPortableSnapshotPref(preferenceStore)
        return matchedCount
    }
}
