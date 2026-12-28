package eu.kanade.tachiyomi.r7a

import android.content.SharedPreferences
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.source.sourcePreferences
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.PortableBridgeLink
import eu.kanade.tachiyomi.ui.manga.PortableMangaMeta
import eu.kanade.tachiyomi.ui.manga.PortableMangaRef
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.manga.TakimiPortableTachibkSnapshot
import eu.kanade.tachiyomi.ui.manga.TakimiScanlatorPinStore
import eu.kanade.tachiyomi.ui.reader.TakimiBannerFilterStore
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

// KMK -->
/** Disposable installation only. Exercises the real shared store and the native .tachibk restore boundary. */
class PortableSectionsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    @Test
    fun categoryIsolationAndRollback() = runBlocking {
        val source = 7522134L
        val url = "/portable/220"
        MangaRestorer(false).restore(BackupManga(source, url, "existing"), emptyList())
        val owner = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, source))
        check(prefs.edit().putInt("default_category", 51).putStringSet("library_update_categories", setOf("51")).commit())
        val payload = """
            {
              "schemaVersion":2,
              "mangaMeta":[
                {"sourceId":$source,"url":"$url","note":"v2","freezeExempt":true,"categoryManualLocked":true}
              ],
              "categoryRules":[{"categoryName":"Legacy","rule":{"categoryId":77,"minRating":5}}],
              "radarBatchCategoryNames":["Legacy"],
              "frozenCategoryName":"Legacy",
              "unconfirmedFrozenCount":3
            }
        """.trimIndent()
        val sourceKey = "source_$source"
        val backup = Backup(
            backupManga = emptyList(),
            backupCategories = listOf(BackupCategory("Legacy", order = 1, id = 77)),
            backupPreferences = listOf(
                BackupPreference("default_category", IntPreferenceValue(0)),
                BackupPreference("library_update_categories", StringSetPreferenceValue(setOf("0", "77"))),
                BackupPreference(TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY, StringPreferenceValue(payload)),
            ),
            backupSourcePreferences = listOf(
                BackupSourcePreferences(sourceKey, listOf(BackupPreference("default_category", IntPreferenceValue(202)))),
            ),
        )
        val restorer = BackupRestorer(context, BackupNotifier(context), false)
        val options = RestoreOptions(false, false, true, false, true, false)
        check(restorer.restore(backup, options, notifyCompletion = false) == 0)
        check(sourcePreferences(sourceKey).getInt("default_category", -1) == 202)
        // Disabling category writes cannot make the source archive complete.
        check(restorer.omittedFrozen == 3)
        check(restorer.diagnosticCounts()["backup_frozen_omitted"] == 3)
        check(Injekt.get<GetCategories>().await().none { it.name == "Legacy" })
        check(prefs.getInt("default_category", -1) == 51)
        check(prefs.getStringSet("library_update_categories", null) == setOf("51"))
        check(owner.id !in TakimiCategoryRuleEngine.exportManualLockedIdsStrict())
        check(owner.id !in TakimiLibraryAudit.exemptIds.value)
        check(MangaNotesStore.notesMap.value[owner.id] == "v2")

        check(restorer.restore(backup, options.copy(categories = true), notifyCompletion = false) == 0)
        val category = Injekt.get<GetCategories>().await().single { it.name == "Legacy" }
        check(restorer.omittedFrozen == 3)
        check(prefs.getInt("default_category", -1) == 0)
        check(prefs.getStringSet("library_update_categories", null) == setOf("0", "51", category.id.toString()))
        check(owner.id in TakimiCategoryRuleEngine.exportManualLockedIdsStrict())
        check(owner.id in TakimiLibraryAudit.exemptIds.value)
        val rule = TakimiCategoryRuleEngine.exportRulesStrict().single { it.categoryId == category.id }
        check(rule.minRating == 5)
        TakimiCategoryRuleEngine.unlockManual(owner.id)
        check(!TakimiCategoryRuleEngine.importRules(listOf(rule.copy(minRating = 9)), setOf(owner.id)))
        check(owner.id !in TakimiCategoryRuleEngine.exportManualLockedIdsStrict())
        check(TakimiCategoryRuleEngine.exportRulesStrict().single { it.categoryId == category.id } == rule)
        check(prefs.getLong(TakimiLibraryAudit.FROZEN_CATEGORY_ID_PREF_KEY, -1) == category.id)
        check(prefs.getStringSet(SourceRadar.BATCH_CATEGORY_IDS_PREF_KEY, null) == setOf(category.id.toString()))
        verifyBatchFailure(owner)
        verifyConflictingType(restorer, sourceKey)
        verifyCrossStoreFailure(owner)
    }

    private suspend fun verifyCrossStoreFailure(owner: Manga) {
        val donorSource = owner.source + 1
        val donorUrl = "/portable/temporary-donor"
        val getManga = Injekt.get<GetMangaByUrlAndSourceId>()
        val otherUrl = "/portable/second"
        MangaRestorer(false).restore(BackupManga(owner.source, otherUrl, "second"), emptyList())
        val second = checkNotNull(getManga.await(otherUrl, owner.source))
        val metadata = PortableMangaMeta(
            owner.source,
            owner.url,
            note = "uncommitted",
            scanlatorPin = "Team",
            scanlatorManual = true,
            radarIgnored = true,
            categoryManualLocked = true,
        )
        val snapshot = TakimiPortableTachibkSnapshot(
            mangaMeta = listOf(metadata),
            marathonQueue = listOf(PortableMangaRef(owner.source, owner.url)),
            bannerHashes = listOf(1881L),
            bridges = listOf(
                PortableBridgeLink(
                    primarySourceId = owner.source,
                    primaryUrl = owner.url,
                    bridgeSourceId = donorSource,
                    bridgeSourceName = "fixture",
                    bridgeUrl = donorUrl,
                    bridgeTitle = "temporary donor",
                    maxBridgedChapter = 1.0,
                ),
                PortableBridgeLink(
                    primarySourceId = second.source,
                    primaryUrl = second.url,
                    bridgeSourceId = donorSource,
                    bridgeSourceName = "fixture",
                    bridgeUrl = "$donorUrl/2",
                    bridgeTitle = "second donor",
                    maxBridgedChapter = 2.0,
                ),
            ),
        )
        val queue = TakimiMarathonStore.exportQueueStrict()
        val pins = TakimiScanlatorPinStore.exportPinsStrict()
        val banners = TakimiBannerFilterStore.exportEntriesStrict()
        val links = TakimiChapterBridgeStore.exportLinksStrict()
        val ignored = prefs.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, null)
        suspend fun verifyRollback() {
            check(getManga.await(donorUrl, donorSource) == null)
            check(getManga.await("$donorUrl/2", donorSource) == null)
            check(TakimiChapterBridgeStore.exportLinksStrict() == links)
            check(TakimiMarathonStore.exportQueueStrict() == queue)
            check(TakimiScanlatorPinStore.exportPinsStrict() == pins)
            check(TakimiBannerFilterStore.exportEntriesStrict() == banners)
            check(owner.id !in TakimiCategoryRuleEngine.exportManualLockedIdsStrict())
            check(prefs.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, null) == ignored)
        }
        verifyRollback()

        // Fail the real AtomicFile write after allocating a new donor in SQLite.
        val storage = TakimiChapterBridgeStore.javaClass.getDeclaredField("storageFile").apply { isAccessible = true }
        val original = storage.get(TakimiChapterBridgeStore)
        val blocker = File.createTempFile("blocked", ".tmp", context.cacheDir)
        try {
            storage.set(TakimiChapterBridgeStore, File(blocker, "state.json"))
            val result = TakimiBackupManager.restorePortableSnapshot(snapshot, listOf(owner))
            check(result.restoreFailures == mapOf("portable_bridges" to 1)) { result.toString() }
        } finally {
            storage.set(TakimiChapterBridgeStore, original)
            TakimiChapterBridgeStore.init(context)
            blocker.delete()
        }
        verifyRollback()
        check(MangaNotesStore.notesMap.value[owner.id] == "local-v2")

        // The reader sees the newly registered link before the editor reports failure.
        // Its donor will cease to exist on rollback, while the newer local note must survive.
        var provisionalRead = false
        val faulty = InterceptCommit(prefs) {
            val provisional = checkNotNull(TakimiChapterBridgeStore.getLinkForPrimary(owner.id))
            TakimiChapterBridgeStore.onBridgeChapterRead(provisional.bridgeMangaId, 9.0)
            provisionalRead = TakimiChapterBridgeStore.getLinkForPrimary(owner.id)?.isChapterReadViaBridge(9.0) == true
            MangaNotesStore.setNote(owner.id, "keep-edit")
        }
        val failed = TakimiBackupManager.restorePortableSnapshot(snapshot, listOf(owner), AndroidPreferenceStore(context, faulty))
        check(failed.restoreFailures == mapOf("portable_metadata_commit" to 1)) { failed.toString() }
        check(provisionalRead)
        verifyRollback()
        check(MangaNotesStore.notesMap.value[owner.id] == "keep-edit")

        val retry = snapshot.copy(mangaMeta = listOf(metadata.copy(note = null)))
        // Cancellation after the final editor write must not split a successful SQLite commit
        // from its JSON graph. Check before any retry can repair a missing link.
        coroutineScope {
            val operation = launch {
                val caller = currentCoroutineContext().job
                val late = InterceptCommit(prefs, commitResult = true) { caller.cancel() }
                TakimiBackupManager.restorePortableSnapshot(retry, listOf(owner, second), AndroidPreferenceStore(context, late))
            }
            operation.join()
            check(operation.isCancelled)
        }
        val committed = checkNotNull(getManga.await(donorUrl, donorSource))
        val committedLink = checkNotNull(TakimiChapterBridgeStore.getLinkForPrimary(owner.id))
        check(committedLink.bridgeMangaId == committed.id && !committedLink.isChapterReadViaBridge(9.0))
        check(owner.id.toString() in prefs.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, null).orEmpty())
        repeat(2) {
            val result = TakimiBackupManager.restorePortableSnapshot(retry, listOf(owner))
            check(result.success) { result.toString() }
        }
        val donor = checkNotNull(getManga.await(donorUrl, donorSource))
        check(TakimiChapterBridgeStore.getLinkForPrimary(owner.id)?.bridgeMangaId == donor.id)
        val secondDonor = checkNotNull(getManga.await("$donorUrl/2", donorSource))
        val oldLink = checkNotNull(TakimiChapterBridgeStore.getLinkForPrimary(second.id))
        check(oldLink.bridgeMangaId == secondDonor.id)
        check(TakimiMarathonStore.exportQueueStrict().count { it == owner.id } == 1)
        check(TakimiScanlatorPinStore.exportPinsStrict().single { it.mangaId == owner.id }.scanlator == "Team")
        check(TakimiBannerFilterStore.exportEntriesStrict().count { it.hash == 1881L } == 1)
        check(owner.id in TakimiCategoryRuleEngine.exportManualLockedIdsStrict())
        check(owner.id.toString() in prefs.getStringSet(SourceRadar.IGNORED_MANGA_PREF_KEY, null).orEmpty())
        check(MangaNotesStore.notesMap.value[owner.id] == "keep-edit")

        // A reader changes one previously established link during the failed commit.
        // Keep this progress, undo the second link, and expose the partial rollback.
        val changed = snapshot.copy(bridges = snapshot.bridges.map { it.copy(maxBridgedChapter = 5.0) })
        val concurrent = InterceptCommit(prefs) { TakimiChapterBridgeStore.onBridgeChapterRead(donor.id, 9.0) }
        val conflict = TakimiBackupManager.restorePortableSnapshot(changed, listOf(owner, second), AndroidPreferenceStore(context, concurrent))
        check(conflict.restoreFailures == mapOf("portable_metadata_commit" to 1, "portable_rollback" to 1)) { conflict.toString() }
        check(TakimiChapterBridgeStore.getLinkForPrimary(owner.id)?.isChapterReadViaBridge(9.0) == true)
        check(TakimiChapterBridgeStore.getLinkForPrimary(second.id) == oldLink)
        check(MangaNotesStore.notesMap.value[owner.id] == "keep-edit")
    }

    private suspend fun verifyConflictingType(restorer: BackupRestorer, sourceKey: String) {
        val source = sourcePreferences(sourceKey)
        check(source.edit().putString("page", "local").commit())
        val settings = listOf(BackupPreference("page", IntPreferenceValue(2)), BackupPreference("layout", IntPreferenceValue(7)))
        val backup = Backup(emptyList(), backupSourcePreferences = listOf(BackupSourcePreferences(sourceKey, settings)))
        val appOnly = RestoreOptions(false, false, true, false, false, false)
        check(restorer.restore(backup, appOnly, notifyCompletion = false) == 0)
        check(!source.contains("layout"))
        val sourceOnly = appOnly.copy(appSettings = false, sourceSettings = true)
        check(restorer.restore(backup, sourceOnly, notifyCompletion = false) == 1)
        check(source.getString("page", null) == "local" && source.getInt("layout", -1) == 7)
    }

    private suspend fun verifyBatchFailure(owner: Manga) {
        val metadata = PortableMangaMeta(
            owner.source,
            owner.url,
            note = "import",
            rating = 9,
            pinned = true,
            radarQuery = "fixture",
            scanPreset = "vivid",
            autoScrollSpeed = 1.5f,
        )
        val snapshot = TakimiPortableTachibkSnapshot(mangaMeta = listOf(metadata))
        val before = prefs.all
        val keys = listOf(
            TakimiMetadataStore.PINNED_PREF_KEY,
            TakimiMetadataStore.RATINGS_PREF_KEY,
            TakimiMetadataStore.RADAR_QUERIES_PREF_KEY,
            TakimiScanEnhancer.SCAN_PRESETS_MAP_KEY,
            TakimiScanEnhancer.MANGA_AUTOSCROLL_SPEEDS_KEY,
        )
        // The final adapter refuses the data. Earlier validated maps must not have been published.
        val invalid = snapshot.copy(mangaMeta = listOf(metadata.copy(autoScrollSpeed = 15f)))
        val rejected = TakimiBackupManager.restorePortableSnapshot(invalid, listOf(owner))
        check(rejected.restoreFailures == mapOf("portable_auto_scroll" to 1))
        check(MangaNotesStore.notesMap.value[owner.id] == "v2")
        check(keys.all { prefs.all[it] == before[it] })

        val invalidRating = snapshot.copy(mangaMeta = listOf(metadata.copy(rating = 11)))
        val refusedRating = TakimiBackupManager.restorePortableSnapshot(invalidRating, listOf(owner))
        check(refusedRating.restoreFailures == mapOf("portable_ratings" to 1))
        check(keys.all { prefs.all[it] == before[it] })

        // A disk failure can be reported after Android has already published in-memory changes.
        val faulty = InterceptCommit(prefs) { MangaNotesStore.setNote(owner.id, "newer") }
        val result = TakimiBackupManager.restorePortableSnapshot(snapshot, listOf(owner), AndroidPreferenceStore(context, faulty))
        check(result.restoreFailures == mapOf("portable_metadata_commit" to 1))
        check(keys.all { prefs.all[it] == before[it] })
        check(MangaNotesStore.notesMap.value[owner.id] == "newer")
        check("newer" in prefs.getString(MangaNotesStore.NOTES_PREF_KEY, "").orEmpty())
        check(TakimiMetadataStore.getRating(owner.id) == 0 && !TakimiMetadataStore.isPinned(owner.id))

        val retry = snapshot.copy(mangaMeta = listOf(metadata.copy(note = null)))
        repeat(2) { check(TakimiBackupManager.restorePortableSnapshot(retry, listOf(owner)).success) }
        check(MangaNotesStore.notesMap.value[owner.id] == "newer")
        check(TakimiMetadataStore.getRating(owner.id) == 9 && TakimiMetadataStore.isPinned(owner.id))
        check(TakimiMetadataStore.getRadarQuery(owner.id) == "fixture")
        check(TakimiScanEnhancer.exportPresetsStrict()[owner.id.toString()] == "vivid")
        check(TakimiScanEnhancer.exportSpeedsStrict()[owner.id.toString()] == 1.5f)

        // Local v2 JSON is still supported on the original database. Native restore must not use its numeric IDs.
        val local = """{"schemaVersion":2,"notes":{"${owner.id}":"local-v2"},"ratings":{"${owner.id}":8}}"""
        check(runCatching { TakimiBackupManager.decodePortableSnapshot(local) }.exceptionOrNull() is IllegalArgumentException)
        val mixed = """{"schemaVersion":2,"mangaMeta":[],"notes":{"${owner.id}":"lost"}}"""
        check(runCatching { TakimiBackupManager.decodePortableSnapshot(mixed) }.exceptionOrNull() is IllegalArgumentException)
        check(!TakimiBackupManager.importPortableJson(mixed).success)
        check(MangaNotesStore.notesMap.value[owner.id] == "newer")
        check(TakimiBackupManager.importFromJson(local).success)
        check(MangaNotesStore.notesMap.value[owner.id] == "local-v2")
        check(TakimiMetadataStore.getRating(owner.id) == 8)
    }

    private class InterceptCommit(
        private val target: SharedPreferences,
        private val commitResult: Boolean = false,
        private val afterWrite: () -> Unit,
    ) : SharedPreferences by target {
        private var intercept = true

        override fun edit(): SharedPreferences.Editor {
            val actual = target.edit()
            if (!intercept) return actual
            intercept = false
            return object : SharedPreferences.Editor by actual {
                override fun commit(): Boolean {
                    check(actual.commit())
                    afterWrite()
                    return commitResult
                }
            }
        }
    }
}
// KMK <--
