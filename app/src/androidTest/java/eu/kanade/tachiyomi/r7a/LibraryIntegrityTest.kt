package eu.kanade.tachiyomi.r7a

import androidx.test.platform.app.InstrumentationRegistry
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.download.SmartAheadCompletion
import eu.kanade.tachiyomi.data.download.SmartAheadDownloadPlanner
import eu.kanade.tachiyomi.data.sync.applyRemoteRemoval
import eu.kanade.tachiyomi.ui.history.HistoryScreenModel
import eu.kanade.tachiyomi.ui.library.AuditMangaSnapshot
import eu.kanade.tachiyomi.ui.library.CategoryAutoRule
import eu.kanade.tachiyomi.ui.library.CategoryMangaCandidate
import eu.kanade.tachiyomi.ui.library.CategoryRuleStatusFilter
import eu.kanade.tachiyomi.ui.library.TakimiCategoryRuleEngine
import eu.kanade.tachiyomi.ui.library.TakimiLibraryAudit
import eu.kanade.tachiyomi.ui.library.TakimiReleasePredictor
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.library.releasePredictionIdentity
import eu.kanade.tachiyomi.ui.manga.RadarIdentityPolicy
import eu.kanade.tachiyomi.ui.manga.RadarSourceHealth
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.usecases.TakimiMigrationJournal
import mihon.domain.migration.usecases.TakimiMigrationJournal.Stage
import org.junit.Test
import tachiyomi.data.DatabaseHandler
import tachiyomi.domain.category.interactor.CreateCategoryWithName
import tachiyomi.domain.category.interactor.GetCategories
import tachiyomi.domain.category.interactor.SetMangaCategories
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.interactor.GetDuplicateLibraryManga
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.workTitles
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.time.ZoneId
import java.util.concurrent.TimeUnit

// KMK -->
/** The workflow force-stops the app between seed, recovery and failure scenarios. */
class LibraryIntegrityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val bridge = TakimiChapterBridgeStore
    private val journal = TakimiMigrationJournal
    private val audit = TakimiLibraryAudit
    private val rules = TakimiCategoryRuleEngine
    private val ahead = SmartAheadDownloadPlanner
    private val prediction = TakimiReleasePredictor

    private fun file(key: String) = File(context.filesDir, "takimisu_$key.json")
    private fun failWrite(key: String, action: () -> Unit) {
        val pending = File(file(key).path + ".new")
        check(pending.mkdir())
        File(pending, "block").writeText("fixture")
        try {
            action()
        } finally {
            check(pending.deleteRecursively())
        }
    }

    private fun init() {
        journal.init(context)
        bridge.init(context)
        audit.init(context)
        rules.init(context)
        ahead.init(context)
        RadarSourceHealth.init(context)
        prediction.init(context)
    }

    private fun snapshot(id: Long) = AuditMangaSnapshot(
        id, 12, "Old series", true, false, listOf(3, 4), 5.0, 1000, 0, mangaUrl = "/old/$id",
    )

    private val candidate = CategoryMangaCandidate(51, 12, "test", "Series", listOf("Action"), CategoryRuleStatusFilter.ONGOING)
    private val day = TimeUnit.DAYS.toMillis(1)
    private val options = setOf(3L, 4L, 5L)
    private val manual = SmartAheadCompletion(100, 51, 12, "/series", "/c", "first", null, 1000)

    private suspend fun manga(url: String, source: Long = 12): Manga =
        checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, source))

    @Test
    fun aliasAndBridge() = runBlocking {
        init()
        val alt = "Emperor of Solo Play"
        val local = BackupManga(
            12,
            "/work",
            "The King of Soloplay",
            description = "Alternative titles: $alt / 솔플의 제왕",
            customDescription = "Edited synopsis",
            initialized = true,
        )
        MangaRestorer().restore(local, emptyList())
        val owner = manga("/work")
        val search = Manga.create().copy(id = 10000, source = 13, url = "/new", ogTitle = alt)
        val duplicates = Injekt.get<GetDuplicateLibraryManga>()
        check(duplicates(search).single().manga.id == owner.id)
        check(duplicates(search.copy(ogTitle = "$alt Season 2", ogDescription = "Alternative titles: $alt")).isEmpty())
        check(duplicates(search.copy(ogTitle = "The King of Soloplay ２", ogDescription = "Alternative titles: $alt")).isEmpty())
        check(duplicates(search.copy(ogTitle = "Unrelated story", ogDescription = "Alternative titles: $alt")).isEmpty())
        check(duplicates(search.copy(ogTitle = "Unrelated story", ogDescription = "Alternative titles: $alt / 솔플의 제왕")).single().manga.id == owner.id)
        check(duplicates(search.copy(ogTitle = "Другое название / $alt")).single().manga.id == owner.id)
        check(duplicates(search.copy(ogTitle = "$alt Remake", ogDescription = "Alternative titles: $alt")).isEmpty())
        check(SourceRadar.extractFallbackQueriesForManga(owner).contains(alt))
        check(RadarIdentityPolicy.accepts(owner.workTitles(), search.workTitles(), null, null, null, null))
        val donor = BackupManga(13, "/donor", alt, chapters = listOf(BackupChapter("/c", "Chapter 8", read = true, chapterNumber = 8f)))
        donor.favorite = false
        MangaRestorer().restore(donor, emptyList())
        val other = manga("/donor", 13)
        val history = HistoryScreenModel()
        try {
            history.addFavorite(other.id)
            val warning = withTimeout(15000) {
                history.state.first { it.dialog is HistoryScreenModel.Dialog.DuplicateManga }.dialog
            } as HistoryScreenModel.Dialog.DuplicateManga
            check(warning.manga.id == other.id && warning.duplicates.single().manga.id == owner.id)
            check(!manga("/donor", 13).favorite)
        } finally {
            history.screenModelScope.cancel()
        }
        check(Injekt.get<UpdateManga>().awaitUpdateFavorite(other.id, true))
        val duplicate = TakimiV21Coordinator.findLibraryDuplicates(forceRefresh = true).single().pair
        check(setOf(duplicate.firstMangaId, duplicate.secondMangaId) == setOf(owner.id, other.id))
        TakimiV21Coordinator.clearCachedDuplicates()
        val claims = listOf(owner.id, 5000L).map { id ->
            async(Dispatchers.IO) { bridge.registerBridge(id, other.id, 13, "test", "/donor", 7.0) }
        }.awaitAll()
        check(claims.count { it } == 1)
        val winner = bridge.exportLinksStrict().single()
        check(!bridge.registerBridge(other.id, winner.primaryMangaId, 12, "loop", "/work", 7.0))
        check(!bridge.registerBridge(other.id, 8000, 12, "chain", "/end", 7.0))
        check(!bridge.importLinks(listOf(winner.copy(primaryMangaId = 9000))))
        check(bridge.importLinks(listOf(winner)))
        val chapter = Injekt.get<GetChaptersByMangaId>().awaitStrict(other.id).single()
        bridge.onBridgeChapterRead(chapter, winner)
        check(bridge.exportLinksStrict().single().readRecords.single().chapterId == chapter.id)
    }

    @Test
    fun retireBridgeAndSeedRules() = runBlocking {
        init()
        val donor = manga("/donor", 13)
        val link = bridge.exportLinksStrict().single()
        val chapters = Injekt.get<GetChaptersByMangaId>().awaitStrict(donor.id)
        check(!bridge.retireIntoDonor(link, donor.copy(url = "/changed"), chapters))
        check(!bridge.retireIntoDonor(link, donor, chapters.map { it.copy(read = false) }))
        check(bridge.retireIntoDonor(link, donor, chapters))
        check(!bridge.isBridgeManga(donor.id))
        val item = snapshot(50)
        val invalid = listOf(
            item.copy(isPinned = true),
            item.copy(isOngoing = false),
            item.copy(latestChapterTimestamp = 0),
            item.copy(latestChapterTimestamp = 101 * day),
            item.copy(latestChapterNumber = Double.NaN),
        )
        check(audit.planAutoFreeze(invalid, 5, nowMillis = 100 * day).isEmpty())
        check(audit.planAutoFreeze(listOf(item), 5, nowMillis = 100 * day).single().mangaId == 50L)
        check(audit.commitFrozen(item, 5, 100 * day) != null)
        rules.saveRule(CategoryAutoRule(4, includeTags = listOf("Action"), excludeTags = listOf("Horror")))
        check(rules.evaluateOnAdd(candidate, options).matchedCategoryIds == listOf(4L))
        check(rules.evaluateOnAdd(candidate.copy(genres = listOf("Action", "Horror")), options).matchedCategoryIds.isEmpty())
        check(rules.evaluateOnAdd(candidate.copy(mangaId = 50), options).matchedCategoryIds.isEmpty())
        rules.markManuallyCategorized(candidate.mangaId)
        ahead.recordVerifiedCompletion(manual)
        check(ahead.verifiedCompletion(manual.chapterId) == null)
        val artifact = File(context.filesDir, "offline.cbz").apply { writeText("owned fixture") }
        ahead.recordVerifiedCompletion(manual.copy(artifactUri = artifact.toURI().toString(), artifactName = artifact.name))
        ahead.recordMangaOpened(51, 100 * day)
        val now = System.currentTimeMillis()
        val identity = releasePredictionIdentity(12, "/series")
        file("release_predictor_cache").writeText(
            """{"updatedAtMs":$now,"entries":[{"mangaId":51,"computedAtMs":$now,"stableEnoughToDefer":true,"observedLastUpdateMs":$now,"identity":"$identity","zoneId":"${ZoneId.systemDefault().id}","medianCycleDays":7.0,"predictedNextMs":${now + 7 * day}}]}""",
        )
        File(context.filesDir, "clock").writeText(now.toString())
        Unit
    }

    @Test
    fun restoredRulesAndPrediction() {
        init()
        check(bridge.exportLinksStrict().isEmpty())
        check(audit.evaluateAutoRestoreOnUpdate(50, 0, 5.0, 1000, options) == null)
        check(audit.evaluateAutoRestoreOnUpdate(50, 1, 6.0, 101 * day, setOf(4, 5))?.restoreCategoryIds == listOf(4L))
        check(rules.evaluateOnAdd(candidate, options).matchedCategoryIds.isEmpty())
        check(rules.planBulkSort(listOf(candidate), options).isEmpty())
        rules.unlockManual(51)
        check(rules.planBulkSort(listOf(candidate.copy(isPinned = true)), options).isEmpty())
        check(rules.planBulkSort(listOf(candidate), options, setOf(51)).isEmpty())
        check(rules.planBulkSort(listOf(candidate), options).single().matchedCategoryIds == listOf(4L))
        check(ahead.getActiveMangaIds(nowMillis = 101 * day) == setOf(51L))
        check(ahead.getActiveMangaIds(nowMillis = 107 * day).isEmpty())
        check(ahead.verifiedCompletion(100)?.artifactName == "offline.cbz")
        ahead.revokeSourceOwnership(12)
        check(ahead.verifiedCompletion(100) == null && File(context.filesDir, "offline.cbz").isFile)
        val now = File(context.filesDir, "clock").readText().toLong()
        check(prediction.shouldDeferInSmartWindow(51, true, now, now, 12, "/series"))
        check(!prediction.shouldDeferInSmartWindow(51, true, now, now, 13, "/series"))
        check(!prediction.shouldDeferInSmartWindow(51, true, now + 1, now, 12, "/series"))
        check(!prediction.shouldDeferInSmartWindow(51, true, now, now + 7 * day, 12, "/series"))
        prediction.invalidateManga(51)
        check(!prediction.shouldDeferInSmartWindow(51, true, now, now, 12, "/series"))
    }

    @Test
    fun journalAndRadarEvidence() {
        init()
        check(ahead.verifiedCompletion(100) == null)
        val now = File(context.filesDir, "clock").readText().toLong()
        check(!prediction.shouldDeferInSmartWindow(51, true, now, now, 12, "/series"))
        val health = RadarSourceHealth
        for (code in listOf(401, 403, 404, 410, 451)) {
            health.recordFailure(60, "fixture", httpCode = code)
        }
        check(60L !in health.entries.value)
        health.recordFailure(60, "fixture", httpCode = 429)
        check(health.shouldSkipInBatch(60))
        health.recordSuccess(60)
        check(health.shouldSkipInBatch(60))
        health.clearSource(60)
        check(!health.shouldSkipInBatch(60))
        for (stage in Stage.entries) {
            val id = 10000L + stage.ordinal * 2
            var entry = TakimiMigrationJournal.Entry(
                TakimiMigrationJournal.Identity(id, 12, "/a/$id"), TakimiMigrationJournal.Identity(id + 1, 13, "/b/$id"),
                true, 0, 100, true, operationId = "migration-$id", destinationFavoriteBefore = false,
                destinationDateAddedBefore = 0, destinationDateAddedAfter = 100,
            )
            check(journal.begin(entry) && !journal.begin(entry))
            check(!bridge.registerBridge(id, id + 1, 13, "migration", "/b/$id", 0.0))
            for (next in Stage.entries.drop(1).take(stage.ordinal)) {
                val old = entry
                entry = checkNotNull(journal.advance(entry, next))
                check(!journal.finish(old))
            }
        }
        check(journal.pending().size == Stage.entries.size)
    }

    @Test
    fun verifyJournalAndStorageFailures() {
        init()
        val restored = journal.pending()
        check(restored.map { it.stage }.toSet() == Stage.entries.toSet())
        for (row in restored) {
            check(!journal.finish(row.copy(operationId = "stale")))
            val before = journal.pending()
            failWrite("migration_journal") {
                val next = Stage.entries.getOrNull(row.stage.ordinal + 1)
                if (next == null) check(!journal.finish(row)) else check(journal.advance(row, next) == null)
                check(!journal.recoveryStatus().available)
                check(!journal.canStart(row.original.id, row.destination.id))
            }
            journal.init(context)
            check(journal.recoveryStatus().available && journal.pending() == before)
            check(journal.finish(row))
        }
        failWrite("migration_journal") {
            check(!journal.begin(restored.first()))
            check(!journal.recoveryStatus().available)
        }
        val saved = file("migration_journal").readBytes()
        try {
            file("migration_journal").writeText("[{")
            journal.init(context)
            check(!journal.recoveryStatus().available && !journal.begin(restored.first()))
            check(file("migration_journal").readText() == "[{")
        } finally {
            file("migration_journal").writeBytes(saved)
        }
        journal.init(context)
        check(journal.recoveryStatus().available && journal.pending().isEmpty())
        failWrite("chapter_bridge") {
            check(!bridge.registerBridge(80, 81, 12, "fail", "/fail", 1.0))
            check(!bridge.isStorageAvailable() && bridge.getLinkForPrimary(80) == null)
        }
        val frozenBefore = audit.exportFrozenRecordsStrict()
        val lockedBefore = rules.exportManualLockedIdsStrict()
        failWrite("library_audit") {
            check(audit.commitFrozen(snapshot(52), 5) == null)
            check(audit.isFrozen(50) && !audit.isFrozen(52))
            check(audit.exportFrozenRecordsStrict() == frozenBefore)
        }
        failWrite("category_rules") {
            check(!rules.importManualLockedIds(setOf(52)))
            check(rules.exportManualLockedIdsStrict() == lockedBefore)
        }
        val base = file("category_rules")
        val prior = base.readBytes()
        val legacy = File(base.path + ".bak")
        check(legacy.createNewFile())
        try {
            legacy.writeText("{}")
            check(!rules.importManualLockedIds(setOf(52)))
            check(rules.exportManualLockedIdsStrict() == lockedBefore)
            check(base.readBytes().contentEquals(prior) && legacy.readText() == "{}")
        } finally {
            check(legacy.delete())
        }
        check(audit.commitFrozen(snapshot(52), 5) != null)
        check(audit.exportFrozenRecordsStrict().any { it.mangaId == 52L })
        check(rules.importManualLockedIds(setOf(52)))
        check(52L in rules.exportManualLockedIdsStrict())
        failWrite("smart_ahead_state") {
            ahead.recordMangaOpened(52)
            check(52L !in ahead.getActiveMangaIds())
        }
    }

    @Test
    fun competingShelfChanges() = runBlocking {
        init()
        val categories = Injekt.get<GetCategories>()
        val set = Injekt.get<SetMangaCategories>()
        val coordinator = TakimiV21Coordinator
        val target = coordinator.ensureFrozenCategoryId()
        Injekt.get<CreateCategoryWithName>().await("Manual fixture")
        val manualId = categories.await().single { it.name == "Manual fixture" }.id
        check(target > 0 && target != manualId)
        val row = BackupManga(
            12,
            "/shelf",
            "Series",
            chapters = listOf(BackupChapter("/release", "Chapter 6", chapterNumber = 6f)),
            favoriteModifiedAt = 100,
        )
        MangaRestorer(true).restore(row, emptyList())
        val owner = manga("/shelf")
        val id = owner.id
        val snap = snapshot(id).copy(mangaUrl = owner.url, categoryIds = emptyList())
        fun reserve() = checkNotNull(audit.commitFrozen(snap, target))

        val pinned = reserve()
        check(TakimiMetadataStore.togglePin(id))
        check(!coordinator.applyPendingFreeze(pinned, true) && !audit.isFrozen(id))
        check(!TakimiMetadataStore.togglePin(id))
        val changed = reserve()
        set.awaitStrict(id, listOf(manualId))
        check(!coordinator.applyPendingFreeze(changed, true) && !audit.isFrozen(id))
        check(categories.await(id).single().id == manualId)
        val current = checkNotNull(audit.commitFrozen(snap.copy(categoryIds = listOf(manualId)), target))
        check(!audit.finishFrozenRecord(changed))
        check(coordinator.applyPendingFreeze(current, true))
        check(categories.await(id).single().id == target)
        val releases = Injekt.get<GetChaptersByMangaId>().awaitStrict(id)
        check(releases.size == 1 && coordinator.onMangaChaptersUpdated(owner, releases) == releases)
        check(!audit.isFrozen(id) && categories.await(id).single().id == manualId)

        set.awaitStrict(id, emptyList())
        val removed = reserve()
        val live = manga("/shelf")
        Injekt.get<DatabaseHandler>().await(true) {
            applyRemoteRemoval(live, live, BackupManga(12, "/shelf", "Series", favorite = false, favoriteModifiedAt = 200))
        }
        check(!coordinator.applyPendingFreeze(removed, true))
        check(!audit.isFrozen(id) && categories.await(id).none { it.id == target })
        staleBridgeReleases()
    }

    private suspend fun staleBridgeReleases() {
        val primary = BackupManga(
            12,
            "/bridge-primary",
            "Primary",
            chapters = listOf(
                BackupChapter("/eight", "Chapter 8", chapterNumber = 8f),
                BackupChapter("/nine", "Chapter 9", chapterNumber = 9f),
            ),
        )
        val donor = BackupManga(
            13,
            "/bridge-donor",
            "Donor",
            chapters = listOf(BackupChapter("/translated", "Chapter 8", read = true, chapterNumber = 8f)),
        )
        MangaRestorer().restore(primary, emptyList())
        MangaRestorer().restore(donor, emptyList())
        val owner = manga(primary.url)
        val translated = manga(donor.url, 13)
        val chapters = Injekt.get<GetChaptersByMangaId>()
        val stale = chapters.awaitStrict(owner.id)
        check(stale.size == 2 && stale.none { it.read })
        check(bridge.registerBridge(owner.id, translated.id, 13, "fixture", donor.url, 8.0))
        bridge.onBridgeChapterRead(chapters.awaitStrict(translated.id).single())
        // A concurrent reader reconciled the bridge after the remote fetch returned.
        check(TakimiV21Coordinator.reconcileBridgeForPrimary(owner.id) == 1)
        check(chapters.awaitStrict(owner.id).single { it.read }.url == "/eight")
        val signals = TakimiV21Coordinator.onMangaChaptersUpdated(owner, stale)
        check(signals.single().url == "/nine")
    }

    @Test
    fun expireRadarWhileOpen() = runBlocking {
        val stamp = System.currentTimeMillis() - TimeUnit.HOURS.toMillis(36) + 4000
        fun entry(id: Long, source: Long, time: Long) =
            """"$id":{"checkedAtMillis":$time,"match":{"mangaId":$id,"sourceId":$source,"sourceName":"fixture","queryTitle":"sample","currentMaxChapter":1.0,"remoteMaxChapter":3.0,"aheadBy":2,"checkedAtMillis":$time}}"""
        val now = System.currentTimeMillis()
        file("radar_cache").writeText("{" + listOf(entry(81, 71, stamp), entry(82, 72, now), entry(83, 73, now)).joinToString() + "}")
        SourceRadar.initCacheDir(context)
        SourceRadar.ensureAheadMapLoaded()
        check(SourceRadar.aheadMap.value.keys == setOf(81L, 82L, 83L))
        listOf(
            async(Dispatchers.IO) { SourceRadar.ignoreManga(82) },
            async(Dispatchers.IO) { SourceRadar.ignoreSource(73) },
        ).awaitAll()
        check(SourceRadar.matchMap.value.keys == setOf(81L))
        withTimeout(12000) {
            while (SourceRadar.aheadMap.value.isNotEmpty()) delay(100)
        }
        check(SourceRadar.matchMap.value.isEmpty())
        failWrite("radar_cache") { check(!SourceRadar.clearCache()) }
        check(SourceRadar.clearCache())
        check(SourceRadar.getCacheStats().first == 0)
    }
}
// KMK <--
