package eu.kanade.tachiyomi.r7a

import androidx.test.platform.app.InstrumentationRegistry
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.library.LibraryFetchBudget
import eu.kanade.tachiyomi.data.library.LibraryFetchDeadline
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.network.SourceRequestPriority
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.browse.source.SourcesScreen
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.manga.RadarReviewReason
import eu.kanade.tachiyomi.ui.manga.RadarScanResult
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.radarTitleQueries
import exh.ui.smartsearch.SmartSearchScreenModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.source.interactor.UpdateMangaFromRemote
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.service.ChapterIdentity
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.workTitles
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
class RadarDemandTest {
    private class Donor(index: Int = 0) : HttpSource() {
        override val name = "Offline catalogue $index"
        override val lang = "en"
        override val baseUrl = "https://fixture-$index.invalid"
        override val supportsLatest = false
        val requests = AtomicInteger()
        val searches = AtomicInteger()
        val details = ConcurrentLinkedQueue<String>()
        val lists = ConcurrentLinkedQueue<String>()

        @Volatile
        var entered = CompletableDeferred<Unit>()
        val resume = CompletableDeferred<Unit>()
        val exited = CompletableDeferred<Unit>()

        @Volatile
        var restricted = false

        @Volatile
        var hold = false

        @Volatile
        var volumeChapters: List<Int>? = null

        @Volatile
        var keywordOnly = false

        @Volatile
        var aliasOnly = false

        @Volatile
        var staleFirst = false

        val pageRequests = AtomicInteger()

        @Volatile
        var beforeSearch: suspend () -> Unit = {}

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            if (pageRequests.incrementAndGet() == 1) return emptyList()
            return listOf(Page(0, chapter.url + "/page"))
        }

        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage {
            requests.incrementAndGet()
            searches.incrementAndGet()
            beforeSearch()
            if (restricted) error("HTTP 451")
            if (aliasOnly && !query.equals("Emperor of Solo Play", ignoreCase = true)) return MangasPage(emptyList(), false)
            if (keywordOnly && query != "soloplay") return MangasPage(emptyList(), false)
            val resultUrl = if (staleFirst && !query.contains("Emperor", ignoreCase = true)) "/outdated" else "/candidate"
            return MangasPage(
                listOf(
                    SManga.create().apply {
                        url = resultUrl
                        title = "Emperor of Solo Play"
                    },
                ),
                false,
            )
        }

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            requests.incrementAndGet()
            if (fetchDetails) details.add(manga.url)
            if (manga.url == "/removed") error("HTTP error 404. Необходима авторизация через WebView")
            if (fetchChapters) lists.add(manga.url)
            if (fetchChapters && manga.url == "/missing-list") error("HTTP error 404")
            if (hold && fetchChapters) {
                entered.complete(Unit)
                try {
                    resume.await()
                } finally {
                    exited.complete(Unit)
                }
            }
            val volume = if (manga.url == "/outdated") listOf(1, 2, 3) else volumeChapters
            val rows = (volume ?: (1..4).toList()).map { i ->
                SChapter.create().apply {
                    name = if (volume != null) "Том 1 Глава $i" else "Chapter $i"
                    chapter_number = i.toFloat()
                    url = "/candidate/$i"
                }
            }
            return SMangaUpdate(manga, if (fetchChapters) rows else chapters)
        }
    }

    private suspend fun verifyStreamingCancellation(
        radar: SourceRadar,
        tail: Manga,
        registry: MutableStateFlow<Map<Long, Source>>,
        cache: File,
        prefs: PreferenceStore,
    ) {
        val previous = registry.value
        val donors = (1..5).map { index ->
            Donor(20 + index).apply {
                hold = true
                volumeChapters = (252..(253 + index)).toList()
            }
        }
        val second = CompletableDeferred<RadarScanResult>()
        val fifth = CompletableDeferred<RadarScanResult>()
        val memory = prefs.getString("takimisu_radar_donor_memory_v1", "{}")
        val remembered = memory.get()
        fun checkUnpublished() {
            check(tail.id !in SourceRadar.matchMap.value && tail.id !in SourceRadar.aheadMap.value)
            check(!org.json.JSONObject(cache.readText()).has(tail.id.toString()))
            check(memory.get() == remembered)
        }

        registry.value = donors.associateBy { it.id }
        try {
            checkUnpublished()
            withTimeout(30_000) {
                val scan = async {
                    radar.scanWithDetails(
                        tail,
                        force = true,
                        onPartial = { result ->
                            when (result.match?.sourceId) {
                                donors[1].id -> second.complete(result)
                                donors[4].id -> fifth.complete(result)
                                else -> Unit
                            }
                        },
                    )
                }
                try {
                    donors.take(4).forEach { it.entered.await() }
                    check(donors.last().requests.get() == 0)
                    donors[1].resume.complete(Unit)
                    val early = second.await()
                    check(!early.cached && early.match?.aheadBy == 2)
                    check(scan.isActive && !donors.first().exited.isCompleted)
                    checkUnpublished()

                    // The freed slot must start source five without waiting for one, three or four.
                    donors.last().entered.await()
                    donors.last().resume.complete(Unit)
                    val improved = fifth.await()
                    check(!improved.cached && improved.match?.aheadBy == 5)
                    check(scan.isActive && !donors.first().exited.isCompleted)
                    checkUnpublished()
                } finally {
                    scan.cancelAndJoin()
                }
                donors.forEach { it.exited.await() }
                check(tail.id !in SourceRadar.lastStatusMap.value)
                checkUnpublished()
            }
        } finally {
            donors.forEach { it.resume.complete(Unit) }
            registry.value = previous
        }
    }

    // KMK -->
    private suspend fun testReaderRepair(
        radar: SourceRadar,
        registry: MutableStateFlow<Map<Long, Source>>,
        primary: Manga,
        source: Donor,
        original: List<tachiyomi.domain.chapter.model.Chapter>,
    ) {
        val previous = registry.value
        val slow = Donor(51).apply { hold = true }
        val fast = Donor(52)
        val requested = ChapterIdentity.identify("Том 1 Глава 3", 3.0)
        try {
            source.volumeChapters = listOf(1, 2, 3, 4)
            fast.volumeChapters = source.volumeChapters
            registry.value = listOf(source, slow, fast).associateBy { it.id }
            val seen = mutableListOf<Long>()
            val local = original.map { it.copy(name = "Том 1 Глава ${it.chapterNumber.toInt()}") }
            withTimeout(25_000L) {
                radar.findRepairCandidates(
                    manga = primary,
                    localChapters = local,
                    trySameSourceFirst = true,
                    automatic = false,
                    requestedChapter = requested,
                    onReaderCandidate = { candidate, current ->
                        check(current())
                        seen.add(candidate.sourceId)
                        slow.entered.await()
                        // The original site offers a matching chapter but cannot deliver pages.
                        candidate.sourceId == fast.id
                    },
                )
                slow.exited.await()
            }
            check(seen == listOf(source.id, fast.id))
            check(!slow.resume.isCompleted)
            // KMK -->
            verifyBridgeDonors(registry, original.first())
            // KMK <--
        } finally {
            slow.resume.complete(Unit)
            source.volumeChapters = null
            registry.value = previous
        }
    }
    // KMK <--

    private suspend fun verifySuggestedCard(radar: SourceRadar, registry: MutableStateFlow<Map<Long, Source>>) {
        val previous = registry.value
        val source = Donor(50)
        val row = BackupManga(
            source.id,
            "/suggestion-original",
            "The King of Soloplay",
            description = "Alternative titles: Emperor of Solo Play",
            chapters = (1..3).map { i ->
                BackupChapter("/original/$i", "Chapter $i", read = true, chapterNumber = i.toFloat())
            },
            status = SManga.ONGOING,
            initialized = true,
        )
        MangaRestorer().restore(row, emptyList())
        val lookup = Injekt.get<GetMangaByUrlAndSourceId>()
        val primary = checkNotNull(lookup.await(row.url, source.id))
        val chapters = Injekt.get<GetChaptersByMangaId>()
        val original = chapters.awaitStrict(primary.id)
        val suggestion = SManga.create().apply {
            url = "/suggestion-new"
            title = "Emperor of Solo Play"
        }
        val loads = AtomicInteger()
        registry.value = mapOf(source.id to source)
        try {
            // No 404, no other catalogue. The suggestion URL differs from the search fixture's /candidate.
            val result = withTimeout(30_000) {
                radar.scanWithDetails(
                    primary,
                    force = true,
                    onPartial = {},
                    suggestions = {
                        loads.incrementAndGet()
                        listOf(suggestion)
                    },
                )
            }
            val match = checkNotNull(result?.match)
            check(loads.get() == 1 && source.searches.get() == 0)
            check(source.details.toList() == listOf(suggestion.url) && source.lists.toList() == listOf(suggestion.url))
            check(match.sourceId == primary.source && match.remoteUrl == suggestion.url)
            check(match.currentMaxChapter == 3.0 && match.aheadBy == 1 && match.continuationEnd == 4.0)
            // Late suggestions are checked only once on the current site, without opening a new catalogue search.
            val late = radar.scanWithDetails(primary, suggestionsOnly = true, suggestions = { listOf(suggestion) }, onPartial = {})
            check(late?.match?.remoteUrl == suggestion.url && late.match?.aheadBy == 1 && source.searches.get() == 0)
            val old = SManga.create().also {
                it.url = "/outdated"
                it.title = suggestion.title
            }
            val missed = radar.scanWithDetails(primary, suggestionsOnly = true, suggestions = { listOf(old) }, onPartial = {})
            check(missed?.match == null && source.searches.get() == 0)
            check(SourceRadar.matchMap.value[primary.id]?.remoteUrl == suggestion.url)
            // A stale suggestion, a dead guest URL or a sequel with a shared alias must not block search.
            for (link in listOf("/outdated", "/removed", "/sequel")) {
                val stale = SManga.create().apply {
                    url = link
                    title = if (link == "/sequel") "The King of Soloplay 2" else "Emperor of Solo Play"
                    description = "Alternative titles: Emperor of Solo Play"
                }
                val next = radar.scanWithDetails(primary, force = true, suggestions = { listOf(stale) }, onPartial = {})
                check(next?.match?.remoteUrl == "/candidate")
            }
            check("/sequel" !in source.details && source.searches.get() == 3)
            // Old guest failures on the ORIGINAL series used to short-circuit this search.
            for (error in listOf("HTTP error 404. Для просмотра контента необходима авторизация через WebView🌎", "HTTP error 404")) {
                SourceRadar.markBrokenError(primary.id, error)
                try {
                    // A background card check has to inspect the same source even without a button tap.
                    val stale = SManga.create().also {
                        it.url = "/removed"
                        it.title = suggestion.title
                    }
                    val auto = radar.scanWithDetails(primary, force = false, suggestions = { listOf(stale) }, onPartial = {})
                    check(auto?.match?.remoteUrl == "/candidate" && auto.match?.aheadBy == 1 && !auto.cached)
                    val batch = radar.scanWithDetails(primary, batchSourceCounts = mapOf(source.id to 1))
                    check(batch?.match?.remoteUrl == "/candidate" && batch.match?.aheadBy == 1 && !batch.cached)
                    for (url in listOf("/outdated", "/missing-list")) {
                        val old = SManga.create().also {
                            it.url = url
                            it.title = suggestion.title
                        }
                        val next = radar.scanWithDetails(primary, force = true, suggestions = { listOf(old) }, onPartial = {})
                        check(next?.match?.remoteUrl == "/candidate" && next.match?.aheadBy == 1)
                    }
                    source.volumeChapters = listOf(1, 2)
                    val shorter = radar.scanWithDetails(primary, force = true, suggestions = { emptyList() }, onPartial = {})
                    check(shorter?.match == null)
                    source.volumeChapters = listOf(1, 2, 3)
                    val equal = radar.scanWithDetails(primary, force = true, onPartial = {})
                    check(equal?.match?.remoteUrl == "/candidate" && equal.match?.aheadBy == 0)
                    // Equally complete replacements arrived from different searches.
                    val tied = checkNotNull(radar.scanWithDetails(primary, force = true, suggestions = { listOf(old) }, onPartial = {}))
                    check(tied.match == null && tied.review?.reason == RadarReviewReason.MULTIPLE_LINKS)
                    check(tied.review?.candidate?.alternatives?.map { it.remoteUrl }?.toSet() == setOf("/candidate", old.url))
                } finally {
                    source.volumeChapters = null
                    SourceRadar.clearBrokenError(primary.id)
                }
            }
            // Two cards with an exact name. Check the chapter list before deciding this is a tie.
            for (url in listOf("/missing-list", "/outdated", "/other-live")) {
                val other = SManga.create().also {
                    it.url = url
                    it.title = suggestion.title
                }
                val before = source.searches.get()
                val result = radar.scanWithDetails(primary, force = true, suggestions = { listOf(other, suggestion) }, onPartial = {})
                check(result?.match?.remoteUrl == suggestion.url.takeUnless { url == "/other-live" })
                check(source.searches.get() == before)
                if (url == "/other-live") {
                    val review = checkNotNull(result?.review)
                    check(review.reason == RadarReviewReason.MULTIPLE_LINKS)
                    check(review.candidate.alternatives.map { it.remoteUrl }.toSet() == setOf(url, suggestion.url))
                    check(primary.id !in SourceRadar.aheadMap.value && primary.id !in SourceRadar.matchMap.value)
                }
            }
            val beforeCrowded = source.requests.get()
            val crowded = (1..4).map { i ->
                SManga.create().also {
                    it.url = "/crowded/$i"
                    it.title = suggestion.title
                }
            }
            val pending = checkNotNull(radar.scanWithDetails(primary, force = true, suggestions = { crowded }, onPartial = {}))
            check(pending.incomplete && pending.match == null && !pending.cached && source.requests.get() == beforeCrowded)
            // The panel can confirm a fresh address while another catalogue is still waiting for chapters.
            val slow = Donor(69).apply { hold = true }
            registry.value = registry.value + (slow.id to slow)
            try {
                withTimeout(25_000L) {
                    val checked = CompletableDeferred<Unit>()
                    val scan = async {
                        radar.scanWithDetails(primary, force = true, onCurrentSourceChecked = { checked.complete(Unit) }, onPartial = {})
                    }
                    slow.entered.await()
                    checked.await()
                    val beforePanel = source.searches.get()
                    val panel = radar.scanWithDetails(primary, force = true, suggestionsOnly = true, suggestions = { listOf(suggestion) }, onPartial = {})
                    check(panel?.match?.remoteUrl == suggestion.url && source.searches.get() == beforePanel && scan.isActive)
                    scan.cancelAndJoin()
                }
            } finally {
                slow.resume.complete(Unit)
                registry.value = mapOf(source.id to source)
            }
            // The same word index as Suggestions is useful even if its panel is still loading.
            source.keywordOnly = true
            val byKeyword = radar.scanWithDetails(primary, force = true, onPartial = {})
            check(byKeyword?.match?.remoteUrl == "/candidate")
            source.keywordOnly = false
            source.staleFirst = true
            val requested = ChapterIdentity.identify("Chapter 4", 4.0)
            for (automatic in listOf(false, true)) {
                val repair = radar.findRepairCandidate(
                    primary,
                    original,
                    trySameSourceFirst = true,
                    automatic = automatic,
                    sameSourceOnly = true,
                    requestedChapter = requested,
                )
                check(repair?.remoteUrl == "/candidate")
            }
            source.staleFirst = false
            testReaderRepair(radar, registry, primary, source, original)
            // A valid candidate may never point back to the original work behind a donor.
            val excluded = primary.copy(url = "/candidate")
            check(radar.findRepairCandidate(primary, original, true, automatic = false, sameSourceOnly = true, excludedManga = excluded) == null)
            check(lookup.await(row.url, source.id)?.id == primary.id && chapters.awaitStrict(primary.id) == original)

            // The smart search opened from a library row used to lose the original entry's aliases.
            val alternative = Donor(64).apply { aliasOnly = true }
            registry.value = registry.value + (alternative.id to alternative)
            val search = SmartSearchScreenModel(alternative.id, SourcesScreen.SmartSearchConfig(primary.title, primary.id))
            try {
                val state = withTimeout(20_000L) { search.state.first { it != null } }
                check(state is SmartSearchScreenModel.SearchResults.Found)
                check(state.manga.source == alternative.id && state.manga.url == "/candidate" && !state.manga.favorite)
            } finally {
                search.screenModelScope.cancel()
                registry.value = mapOf(source.id to source)
            }
            // Run the same verified move as the Radar button. Keep all reads and leave the new chapter unread.
            check(radar.verifyReplacementIdentity(primary, match.sourceId, match.remoteUrl, match.remoteTitle))
            val destination = Injekt.get<NetworkToLocalManga>().invoke(
                Manga.create().copy(source = match.sourceId, url = match.remoteUrl, ogTitle = match.remoteTitle),
                updateInfo = false,
            )
            // A stalled second probe must release the URL and leave both entries intact for a retry.
            source.hold = true
            try {
                withTimeout(10_000L) {
                    var failure: Exception? = null
                    val probe = Injekt.get<UpdateMangaFromRemote>().probeDonorChapters(
                        source,
                        destination,
                        onSourceFailure = { failure = it },
                        budget = LibraryFetchBudget(totalMillis = 2_000L),
                    )
                    check(probe.exceptionOrNull() is LibraryFetchDeadline && failure === probe.exceptionOrNull())
                    check(source.entered.isCompleted && source.exited.isCompleted && !source.resume.isCompleted)
                    check(chapters.awaitStrict(destination.id, applyFilter = false).isEmpty())
                    check(lookup.await(row.url, source.id)?.favorite == true)
                    check(lookup.await(destination.url, source.id)?.favorite == false)
                }
            } finally {
                source.hold = false
                source.resume.complete(Unit)
            }
            Injekt.get<MigrateMangaUseCase>().migrateVerifiedRadar(primary, destination, setOf(MigrationFlag.CHAPTER))
            check(lookup.await(row.url, source.id)?.favorite == false)
            val migrated = checkNotNull(lookup.await(match.remoteUrl, source.id))
            check(migrated.favorite && migrated.id == destination.id)
            val moved = chapters.awaitStrict(migrated.id, applyFilter = false)
            check(moved.filter { it.read }.map { it.chapterNumber }.sorted() == listOf(1.0, 2.0, 3.0))
            val next = moved.single { !it.read }
            check(next.chapterNumber == 4.0)
            check(!TakimiV21Coordinator.canOpenReplacement(migrated, next, source))
            check(TakimiV21Coordinator.canOpenReplacement(migrated, next, source))
            check(TakimiV21Coordinator.canOpenReplacement(migrated, next, source))
            check(source.pageRequests.get() == 2)
            registry.value = mapOf(source.id to Donor(50))
            check(!TakimiV21Coordinator.canOpenReplacement(migrated, next, source))
        } finally {
            registry.value = previous
            SourceRadar.clearCacheForManga(primary.id)
        }
    }

    private suspend fun sharedSuggestionSearch(radar: SourceRadar, registry: MutableStateFlow<Map<Long, Source>>) {
        val previous = registry.value
        val donor = Donor(63)
        val title = "The King of Soloplay"
        registry.value = mapOf(donor.id to donor)
        try {
            val plan = radar.relatedSearchPlan(donor, onDemand = true)
            withTimeout(15_000) {
                val started = CompletableDeferred<Unit>()
                val release = CompletableDeferred<Unit>()
                donor.beforeSearch = {
                    started.complete(Unit)
                    release.await()
                }
                val panel = async { plan.search(donor, title) }
                started.await()
                val radarPage = async(start = CoroutineStart.UNDISPATCHED) {
                    radar.searchPage(donor, title, SourceRequestPriority.USER_ACTION)
                }
                release.complete(Unit)
                val displayed = checkNotNull(panel.await()).single()
                val found = radarPage.await().single()
                check(found !== displayed && found.url == displayed.url && donor.searches.get() == 1)
                donor.beforeSearch = { error("HTTP 429") }
                withContext(plan) {
                    donor.getRelatedMangaListBySearch(SManga("/a", title)) { _, _ -> error("Rate limited page") }
                }
                // Either worker could have entered the extension before its peer saw the 429.
                val pausedAt = donor.searches.get()
                check(SourceRateLimiter.remainingCooldownMillis(donor.id) > 0L && pausedAt in 2..3)
                withContext(plan) {
                    donor.getRelatedMangaListBySearch(SManga("/a", title)) { _, _ -> error("Unexpected retry") }
                }
                check(plan.search(donor, "new query") == null && donor.searches.get() == pausedAt)
            }
        } finally {
            SourceRateLimiter.reset(donor.id)
            registry.value = previous
        }
    }

    @Test
    fun demandAndInvalidation() = runBlocking {
        // Android ICU rejects unescaped closing braces that the JVM regex engine accepts.
        check("North" in radarTitleQueries("North [archive] {draft} (preview)", ""))
        val manager = Injekt.get<SourceManager>()
        withTimeout(30000) { manager.isInitialized.first { it } }
        val field = manager.javaClass.getDeclaredField("sourcesMapFlow").apply { isAccessible = true }

        @Suppress("UNCHECKED_CAST")
        val registry = field.get(manager) as MutableStateFlow<Map<Long, Source>>
        val before = registry.value
        val donor = Donor()
        val prefs = Injekt.get<PreferenceStore>()
        val radar = SourceRadar(prefs, Injekt.get(), manager)
        SourceRadar.initCacheDir(InstrumentationRegistry.getInstrumentation().targetContext)
        prefs.getBoolean(SourceRadar.NOTIFY_BATCH_PREF_KEY, true).set(false)
        prefs.getBoolean(SourceRadar.AUTO_AFTER_UPDATE_PREF_KEY, false).set(true)
        suspend fun seed(url: String, numbers: List<Int>, complete: Boolean = false, read: Boolean = complete): Manga {
            val row = BackupManga(
                12,
                url,
                "The King of Soloplay",
                description = "Alternative titles: Emperor of Solo Play",
                chapters = numbers.map { i -> BackupChapter("/$i", "Chapter $i", read = read, chapterNumber = i.toFloat()) },
                status = if (complete) SManga.COMPLETED else SManga.ONGOING,
                initialized = true,
            )
            MangaRestorer().restore(row, emptyList())
            return checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, 12))
        }
        try {
            registry.value = mapOf(donor.id to donor)
            val finished = seed("/complete", listOf(1, 2), true)
            val backlog = seed("/backlog", listOf(1, 2, 3))
            val gap = seed("/gap", listOf(1, 3))
            check(radar.scanIfNeeded(finished) == null && radar.scanIfNeeded(backlog) == null)
            check(donor.requests.get() == 0)
            val cache = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir, "takimisu_radar_cache.json")
            val now = System.currentTimeMillis()
            cache.writeText(
                (1000..1349).joinToString(prefix = "{", postfix = "}") { id ->
                    """"$id":{"checkedAtMillis":${now - id}}"""
                },
            )
            val hit = checkNotNull(radar.scanIfNeeded(gap))
            check(SourceRadar.getCacheStats() == (350 to 1))
            val persisted = org.json.JSONObject(cache.readText())
            check(!persisted.has("1349") && persisted.has("1000") && persisted.has(gap.id.toString()))
            SourceRadar.clearCacheForManga(1000)
            check(hit.coveredMissingChapters == listOf(2) && hit.aheadBy == 1)
            val calls = donor.requests.get()
            check(calls == 3 && radar.scanIfNeeded(gap) == hit)
            check(SourceRadar.startBatchScan(automatic = true))
            val end = withTimeout(30000) {
                SourceRadar.batchState.first { !it.isRunning && it.processed == 3 }
            }
            check(end.foundAhead == 1 && donor.requests.get() == calls)
            check(radar.scanIfNeeded(backlog, force = true)?.aheadBy == 1)
            check(donor.requests.get() > calls)
            val ready = seed("/last-unread", listOf(1))
            val start = donor.requests.get()
            val follower = async { radar.scanIfNeeded(ready) }
            val first = checkNotNull(radar.scanIfNeeded(ready))
            check(follower.await() == first && first.aheadBy == 3)
            check(donor.requests.get() == start + 3)
            val tail = seed("/tail", listOf(252, 253), read = true)
            donor.volumeChapters = (252..257).toList()
            val confirmed = checkNotNull(radar.scanIfNeeded(tail, force = true))
            check(confirmed.aheadBy == 4 && confirmed.continuationEnd == 257.0)
            check(SourceRadar.aheadMap.value[tail.id] == 4)
            donor.volumeChapters = listOf(252, 253, 255, 256, 257)
            val uncertain = checkNotNull(radar.scanWithDetails(tail, force = true))
            check(uncertain.match == null && uncertain.review?.reason == RadarReviewReason.MISSING_NEXT)
            check(uncertain.review?.candidate?.remoteUrl == "/candidate")
            check(tail.id !in SourceRadar.matchMap.value && tail.id !in SourceRadar.aheadMap.value)
            val requests = donor.requests.get()
            val cached = checkNotNull(radar.scanWithDetails(tail))
            // Manual and automatic coverage is identical when the original source is missing.
            check(cached.cached && cached.review == uncertain.review && donor.requests.get() == requests)
            val explicit = checkNotNull(radar.scanWithDetails(tail, force = true, onPartial = {}))
            val afterExplicit = donor.requests.get()
            val repeated = checkNotNull(radar.scanWithDetails(tail))
            check(repeated.cached && repeated.review == explicit.review && donor.requests.get() == afterExplicit)
            val pool = (1..5).map { Donor(it).apply { hold = true } }
            registry.value = pool.associateBy { it.id }
            try {
                // Repair restricted to the missing original source must not sweep unrelated catalogues.
                check(radar.findRepairCandidate(tail, emptyList(), true, automatic = false, sameSourceOnly = true) == null)
                check(pool.all { it.requests.get() == 0 })
                withTimeout(30000) {
                    val pending = async { radar.scanWithDetails(tail, force = true) }
                    pool.take(4).forEach { it.entered.await() }
                    check(pool.last().requests.get() == 0)
                    pending.cancelAndJoin()
                    pool.take(4).forEach { it.exited.await() }
                    check(pool.last().requests.get() == 0 && tail.id !in SourceRadar.lastStatusMap.value)
                }
            } finally {
                pool.forEach { it.resume.complete(Unit) }
            }
            registry.value = pool.take(3).associateBy { it.id }
            pool[0].volumeChapters = listOf(252, 253)
            pool[1].volumeChapters = listOf(250, 251)
            pool[2].restricted = true
            val partial = checkNotNull(radar.scanWithDetails(tail, force = true))
            check(partial.dataPath == "partial" && partial.match == null)
            check(partial.reasons?.get("source_http_451") == 1)
            check(partial.reasons?.get("same_max") == 1 && partial.reasons?.get("behind") == 1)
            pool[2].restricted = false
            pool[2].volumeChapters = (252..257).toList()
            val recovered = checkNotNull(radar.scanWithDetails(tail))
            check(!recovered.cached && recovered.match?.aheadBy == 4)
            SourceRadar.clearCacheForManga(tail.id)
            verifyStreamingCancellation(radar, tail, registry, cache, prefs)
            registry.value = mapOf(donor.id to donor)
            donor.volumeChapters = null
            SourceRadar.clearCacheForManga(ready.id)
            donor.hold = true
            withTimeout(30000) {
                val cancelled = async { radar.scanIfNeeded(ready, force = true) }
                donor.entered.await()
                cancelled.cancelAndJoin()
                check(ready.id !in SourceRadar.matchMap.value)
            }
            donor.entered = CompletableDeferred()
            withTimeout(30000) {
                val delayed = async { radar.scanIfNeeded(gap, force = true) }
                donor.entered.await()
                SourceRadar.clearCacheForManga(gap.id)
                donor.resume.complete(Unit)
                check(delayed.await() == null && gap.id !in SourceRadar.matchMap.value)
            }
            val engine = mihon.feature.migration.list.search.SmartSourceSearchEngine(null, strictSelection = true)
            for (deep in listOf(false, true)) {
                val candidate = engine.findReplacement(Donor(101), gap, gap.workTitles(), deep)
                check(candidate?.url == "/candidate")
            }
            val changing = Donor(100).apply { hold = true }
            registry.value = mapOf(changing.id to changing)
            val limit = prefs.getInt(SourceRadar.MAX_SOURCES_PREF_KEY, 12)
            val previousLimit = limit.get()
            try {
                withTimeout(30000) {
                    val delayed = async { radar.scanIfNeeded(gap, force = true) }
                    changing.entered.await()
                    for (value in listOf(4, previousLimit)) {
                        SourceRadar.searchSettingsChanged()
                        limit.set(value)
                    }
                    changing.resume.complete(Unit)
                    check(delayed.await() == null && gap.id !in SourceRadar.matchMap.value)
                }
            } finally {
                changing.resume.complete(Unit)
                limit.set(previousLimit)
                registry.value = mapOf(donor.id to donor)
            }
            sharedSuggestionSearch(radar, registry)
            verifySuggestedCard(radar, registry)
            val refused = object : PreferenceStore by prefs {
                override fun getStringSet(key: String, defaultValue: Set<String>): tachiyomi.core.common.preference.Preference<Set<String>> {
                    val pref = prefs.getStringSet(key, defaultValue)
                    return object : tachiyomi.core.common.preference.Preference<Set<String>> by pref {
                        override fun set(value: Set<String>) = Unit
                    }
                }
            }
            check(!SourceRadar.ignoreManga(backlog.id, refused))
            check(!SourceRadar.ignoreSource(donor.id, refused))
            check(!radar.isMangaIgnored(backlog.id))
            check(SourceRadar.ignoreManga(backlog.id))
            check(SourceRadar.ignoreSource(donor.id))
            check(!SourceRadar.clearIgnored(refused) && !SourceRadar.clearIgnoredSources(refused))
            check(radar.isMangaIgnored(backlog.id) && SourceRadar.matchMap.value.isEmpty())
        } finally {
            donor.resume.complete(Unit)
            SourceRadar.stopBatchScan()
            registry.value = before
        }
    }
}
// KMK <--
