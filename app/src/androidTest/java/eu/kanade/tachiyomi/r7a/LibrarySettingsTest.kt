package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.paging.PagingSource
import androidx.test.platform.app.InstrumentationRegistry
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.presentation.more.settings.screen.SettingsTakimiBackupScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiDiagnosticsScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiLibraryScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiNetworkScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiRadarScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiReaderScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.r7a.FixtureUi.tap
import eu.kanade.tachiyomi.r7a.FixtureUi.visible
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MetadataMangasPage
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.view.setComposeContent
import exh.debug.SettingsDebugScreen
import exh.metadata.metadata.RankedSearchMetadata
import exh.recs.BrowseRecommendsScreen
import exh.recs.BrowseRecommendsScreenModel
import exh.recs.batch.RankedSearchResults
import exh.recs.sources.StaticResultPagingSource
import kotlinx.collections.immutable.persistentListOf
import kotlinx.coroutines.runBlocking
import mihon.feature.migration.list.MigrationListScreenModel.Dialog.Progress
import mihon.feature.migration.list.MigrationListScreenModel.TransferResult
import mihon.feature.migration.list.components.MigrationProgressDialog
import mihon.feature.migration.list.components.NumberedMoveDialog
import mihon.feature.migration.list.components.ReviewedTitle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.service.ChapterMovePlan
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
internal object FixtureUi {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    fun visible(label: String): AccessibilityNodeInfo {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        val automation = instrumentation.uiAutomation
        val observed = mutableListOf<String>()
        // Compose exposes virtual descendants. Platform text lookup can stop at the ComposeView.
        while (SystemClock.elapsedRealtime() < deadline) {
            val nodes = ArrayDeque<AccessibilityNodeInfo>()
            automation.rootInActiveWindow?.let(nodes::addLast)
            observed.clear()
            while (nodes.isNotEmpty()) {
                val node = nodes.removeFirst()
                if (node.isVisibleToUser) {
                    val value = listOfNotNull(node.text, node.contentDescription).joinToString(" ")
                    if (label in value) return node
                    if (value.isNotBlank()) observed.add(value.take(60))
                }
                repeat(node.childCount) { index -> node.getChild(index)?.let(nodes::addLast) }
            }
            // KMK --> A Compose subtree may have been replaced since the last accessibility event.
            SystemClock.sleep(200)
            automation.clearCache()
            // KMK <--
        }
        error("Missing accessible control: $label. Fixture labels: ${observed.take(16)}")
    }

    fun clickable(label: String): AccessibilityNodeInfo = generateSequence(visible(label)) { it.parent }.first {
        it.isClickable || it.actionList.any { action -> action.id == AccessibilityNodeInfo.ACTION_CLICK }
    }

    fun tap(label: String) {
        val node = clickable(label)
        assertTrue(label, node.isEnabled && node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
        instrumentation.waitForIdleSync()
    }
}

class LibrarySettingsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    @Test
    fun debugTools() {
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setComposeContent { Navigator(SettingsDebugScreen()) }
            }
            val search = context.stringResource(KMR.strings.takimi_debug_title)
            fun filter(label: String) {
                visible(search)
                val nodes = ArrayDeque<AccessibilityNodeInfo>()
                nodes.addLast(checkNotNull(instrumentation.uiAutomation.rootInActiveWindow))
                while (nodes.isNotEmpty()) {
                    val node = nodes.removeFirst()
                    if (node.isEditable && node.isVisibleToUser) {
                        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, label) }
                        assertTrue(node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
                        // KMK --> Wait for the filtered list, then query its current nodes before the single click.
                        instrumentation.waitForIdleSync()
                        instrumentation.uiAutomation.waitForIdle(250L, 8_000L)
                        instrumentation.uiAutomation.clearCache()
                        // KMK <--
                        return
                    }
                    repeat(node.childCount) { index -> node.getChild(index)?.let(nodes::addLast) }
                }
                error("Debug command search unavailable")
            }
            val read = context.stringResource(KMR.strings.takimi_cmd_count_manga_in_database_in_library)
            filter(read.take(8))
            tap(read)
            tap(context.stringResource(KMR.strings.takimi_debug_close))
            val write = context.stringResource(KMR.strings.takimi_cmd_clear_saved_searches)
            filter(write.take(8))
            tap(write)
            visible(context.stringResource(KMR.strings.takimi_debug_warning))
            tap(context.stringResource(MR.strings.action_cancel))
            visible(write)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun recommendationRefresh() {
        val rows = (1..53).associate { i ->
            SManga.create().apply {
                url = "/local-recommendation/$i"
                title = "Volume-$i"
            } to (100 - i)
        }
        val data = RankedSearchResults("Shelf A", SYMR.strings.similar_titles.resourceId, null, rows)
        val merged = BrowseRecommendsScreen.Args.MergedSourceMangas(data)
        val missing = BrowseRecommendsScreen.Args.SingleSourceManga(Long.MAX_VALUE, 0L, "missing")
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            lateinit var navigator: Navigator
            lateinit var model: BrowseRecommendsScreenModel
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    Navigator(BrowseRecommendsScreen(missing, true)) {
                        navigator = it
                        model = it.lastItem.rememberScreenModel(tag = "paging-check") { BrowseRecommendsScreenModel(merged) }
                        val screen = it.lastItem
                        it.saveableState("transition", screen) { screen.Content() }
                    }
                }
            }
            val retry = context.stringResource(MR.strings.action_retry)
            tap(retry)
            visible(retry)
            runBlocking {
                val pages = StaticResultPagingSource(data)
                val results = (1..4).map { pages.requestNextPage(it) as MetadataMangasPage }
                check(results.map { it.mangas.size } == listOf(25, 25, 3, 0))
                check(results.map { it.hasNextPage } == listOf(true, true, false, false))
                check(results.flatMap { it.mangas } == rows.keys.toList())
                check(results.flatMap { it.mangasMetadata }.map { (it as RankedSearchMetadata).rank } == rows.values.toList())
                val params = PagingSource.LoadParams.Refresh<Long>(null, 25, false)
                val first = model.createSourcePagingSource("", FilterList())
                check(first.load(params) is PagingSource.LoadResult.Page && model.recommendationHeader.value?.name == "Shelf A")
                val second = model.createSourcePagingSource("", FilterList())
                check(model.recommendationHeader.value == null && first.load(params) is PagingSource.LoadResult.Invalid)
                check(second.load(params) is PagingSource.LoadResult.Page)
                first.invalidate()
                check(model.recommendationHeader.value?.name == "Shelf A")
                second.invalidate()
                check(model.recommendationHeader.value == null)
            }
            instrumentation.runOnMainSync { navigator.push(BrowseRecommendsScreen(merged, true)) }
            // KMK --> Load the page before checking the header emitted for it.
            visible("Volume-1")
            instrumentation.uiAutomation.clearCache()
            visible("Shelf A")
            // KMK <--
            val next = BrowseRecommendsScreen.Args.MergedSourceMangas(data.copy(recSourceName = "Shelf B", results = rows.filterValues { it == 47 }))
            instrumentation.runOnMainSync { navigator.replace(BrowseRecommendsScreen(next, true)) }
            // KMK -->
            visible("Volume-53")
            instrumentation.uiAutomation.clearCache()
            visible("Shelf B")
            // KMK <--
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun failedMigrationConfirmation() {
        val results = persistentListOf(TransferResult(4, "Same", true), TransferResult(6, "Same", false))
        val finished = Progress(3, false, null, "", results, failures = 1, stopRequested = true)
        check(finished.retryIds() == setOf(6L))
        check(finished.copy(currentTitle = "running").retryIds().isEmpty())
        // KMK -->
        val conflict = finished.copy(
            results = results.adding(TransferResult(8, "Conflict", false, conflicts = 12, unfinished = 1)),
            failures = 2,
        )
        check(conflict.conflictIds() == setOf(8L))
        check(conflict.copy(copying = true).conflictIds().isEmpty())
        check(conflict.copy(currentTitle = "running").conflictIds().isEmpty())
        val copy = java.util.concurrent.CountDownLatch(1)
        // KMK <--
        val retry = java.util.concurrent.CountDownLatch(1)
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    MigrationProgressDialog(finished, {}, {}, { retry.countDown() })
                }
            }
            visible("Обработано 2 из 3")
            visible("Перенесено 1")
            tap("Ошибок 1")
            visible("Все ошибки")
            tap("Повторить неудачные переносы")
            check(retry.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // KMK -->
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    MigrationProgressDialog(
                        conflict.copy(total = 1, failures = 1, results = persistentListOf(conflict.results.last())),
                        {},
                        {},
                        {},
                        { copy.countDown() },
                    )
                }
            }
            visible(context.stringResource(KMR.strings.transfer_conflict, 12, 1))
            tap(context.stringResource(KMR.strings.transfer_copy_conflicts, 1))
            check(copy.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val one = Chapter.create().copy(id = 8, mangaId = 11, name = "Chapter 1", chapterNumber = 1.0, read = true)
            val two = one.copy(id = 9, name = "Chapter 2", chapterNumber = 2.0)
            val replacement = one.copy(id = 18, mangaId = 22, read = false)
            val review = ChapterMovePlan.prepare(listOf(one, two), listOf(replacement), sameSource = false, byNumber = true).review
            val approved = java.util.concurrent.CountDownLatch(1)
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    NumberedMoveDialog(listOf(ReviewedTitle(11L, "Preview", "A → B", review)), {}) {
                        if (it == mapOf(11L to review)) approved.countDown()
                    }
                }
            }
            visible(context.stringResource(KMR.strings.transfer_preview_reads, 1, 2, 0, 0))
            visible(context.stringResource(KMR.strings.transfer_gap_examples, "2"))
            visible(context.stringResource(KMR.strings.transfer_replace_confirm, 0))
            tap(context.stringResource(KMR.strings.transfer_accept_gaps))
            tap(context.stringResource(KMR.strings.transfer_replace_confirm, 1))
            check(approved.await(5, java.util.concurrent.TimeUnit.SECONDS))
            // KMK <--
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    @Test
    fun diagnosticsAndConcurrency() {
        check(android.os.Build.FINGERPRINT.contains("generic") || android.os.Build.MODEL.contains("sdk"))
        val store = Injekt.get<PreferenceStore>()
        val mode = store.getInt(TakimiUpdateAccelerator.PER_SOURCE_CONCURRENCY_KEY, 0)
        mode.set(2)
        LibraryUpdateSummary.setEnabled(store, false)
        // KMK -->
        val searches = listOf(TakimiTimings.Metric.MIGRATION_SEARCH, TakimiTimings.Metric.REPAIR_SEARCH, TakimiTimings.Metric.DUPLICATE_SCAN)
        check(searches.all { TakimiTimings.begin(it) == null })
        // KMK <--
        val intent = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val activity = instrumentation.startActivitySync(intent) as MainActivity
        try {
            lateinit var navigator: Navigator
            instrumentation.runOnMainSync {
                activity.setComposeContent {
                    Navigator(SettingsTakimiDiagnosticsScreen) {
                        navigator = it
                        val screen = it.lastItem
                        it.saveableState("transition", screen) { screen.Content() }
                    }
                }
            }
            tap("Включить диагностику")
            visible("Диагностика включена")
            // KMK -->
            val consent = LibraryUpdateSummary.consentPreference(store).get()
            assertTrue(consent.isNotEmpty())
            searches.forEach { metric -> TakimiTimings.finish(checkNotNull(TakimiTimings.begin(metric))) }
            val conflict = checkNotNull(TakimiTimings.begin(TakimiTimings.Metric.MIGRATION_MOVE))
            val counts = mapOf("missing_number" to 2, "volume_mismatch" to 3)
            TakimiTimings.finish(conflict, "chapter_progress_conflict", units = 5, reasonCounts = counts)
            runBlocking { TakimiTimings.flushPending() }
            val snapshot = checkNotNull(TakimiTimings.exportSnapshot(store, consent)).current
            check(searches.all { snapshot[it]?.samples?.lastOrNull()?.outcome == "returned" })
            val sample = snapshot.getValue(TakimiTimings.Metric.MIGRATION_MOVE).samples.last()
            check(sample.outcome == "chapter_progress_conflict" && sample.units == 5 && sample.reasonCounts == counts)
            // KMK <--
            instrumentation.runOnMainSync { navigator.push(SettingsTakimiLibraryScreen) }
            tap("Потоков на один источник")
            visible("1 поток (бережно)")
            assertEquals(2, mode.get())
            tap("Адаптивно")
            visible("Потоков на один источник")
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (mode.get() != 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(100)
            assertEquals(0, mode.get())
            instrumentation.runOnMainSync { navigator.pop() }
            val missing = android.net.Uri.fromFile(java.io.File(context.cacheDir, "removed-copy.tachibk"))
            val screens = listOf(
                SettingsTakimiRadarScreen to "Радар и источники",
                SettingsTakimiReaderScreen to "Читалка, 144 Гц и сканы",
                SettingsTakimiNetworkScreen to "Сеть и автоочистка",
                SettingsTakimiBackupScreen to "Перенос данных TakimiSU",
                LibraryUpdateErrorScreen() to "Ошибки обновления",
                RestoreBackupScreen(missing.toString()) to "Доступ к копии потерян",
            )
            for ((screen, label) in screens) {
                visible("Диагностика включена")
                instrumentation.runOnMainSync { navigator.push(screen) }
                visible(label)
                instrumentation.runOnMainSync { navigator.pop() }
            }
            tap("Выключить и очистить")
            visible("Диагностика выключена")
            assertTrue(LibraryUpdateSummary.consentPreference(store).get().isEmpty())
            assertTrue(LibraryUpdateSummary.preference(store).get().isEmpty())
            // KMK -->
            check(TakimiTimings.exportSnapshot(store, consent) == null)
            check(searches.all { TakimiTimings.begin(it) == null })
            // KMK <--
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
// KMK <--
