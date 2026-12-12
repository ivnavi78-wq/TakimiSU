package eu.kanade.tachiyomi.r7a

import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.presentation.more.settings.screen.SettingsTakimiBackupScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiDiagnosticsScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiLibraryScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiNetworkScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiRadarScreen
import eu.kanade.presentation.more.settings.screen.SettingsTakimiReaderScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.TakimiUpdateAccelerator
import eu.kanade.tachiyomi.r7a.FixtureUi.tap
import eu.kanade.tachiyomi.r7a.FixtureUi.visible
import eu.kanade.tachiyomi.ui.libraryUpdateError.LibraryUpdateErrorScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.collections.immutable.persistentListOf
import mihon.feature.migration.list.MigrationListScreenModel.Dialog.Progress
import mihon.feature.migration.list.MigrationListScreenModel.TransferResult
import mihon.feature.migration.list.components.MigrationProgressDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tachiyomi.core.common.preference.PreferenceStore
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
            SystemClock.sleep(200)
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
    fun failedMigrationConfirmation() {
        val results = persistentListOf(TransferResult(4, "Same", true), TransferResult(6, "Same", false))
        val finished = Progress(3, false, null, "", results, failures = 1, stopRequested = true)
        check(finished.retryIds() == setOf(6L))
        check(finished.copy(currentTitle = "running").retryIds().isEmpty())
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
            assertTrue(LibraryUpdateSummary.consentPreference(store).get().isNotEmpty())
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
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
// KMK <--
