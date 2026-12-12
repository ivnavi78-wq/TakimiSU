package exh.debug

// KMK -->

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TrailingWidgetBuffer
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.crashCategory
import eu.kanade.tachiyomi.util.system.isDebugBuildType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.plus

class SettingsDebugScreen : Screen() {
    @Composable
    override fun Content() {
        val scope = rememberCoroutineScope()
        val context = LocalContext.current
        var query by remember { mutableStateOf("") }
        var pending by remember { mutableStateOf<DebugCommand?>(null) }
        var running by remember { mutableStateOf<DebugCommand?>(null) }
        var result by remember { mutableStateOf<Pair<String, String>?>(null) }

        fun runCommand(command: DebugCommand) {
            if (running != null || result != null) return
            running = command
            scope.launch {
                val message = try {
                    when (val answer = withContext(Dispatchers.IO) { command.execute(DebugFunctions) }) {
                        false -> context.stringResource(KMR.strings.takimi_debug_failed)
                        null, Unit, true -> context.stringResource(KMR.strings.takimi_debug_done)
                        else -> answer.toString().ifBlank { context.stringResource(KMR.strings.takimi_debug_empty) }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    context.stringResource(KMR.strings.takimi_debug_failed) + " (" + crashCategory(e) + ")"
                } finally {
                    running = null
                }
                result = context.stringResource(command.title) to message
            }
        }

        val filter = query.trim()
        val states = remember(scope) { DebugToggles.entries.associateWith { it.asPref(scope) } }
        val toggles = DebugToggles.entries.filter {
            (it != DebugToggles.ENABLE_DEBUG_OVERLAY || isDebugBuildType || BuildConfig.BUILD_TYPE == "releaseTest") &&
                (context.stringResource(it.label).contains(filter, true) || it.name.contains(filter, true))
        }
        val commands = debugCommands.filter { context.stringResource(it.title).contains(filter, true) }
        Scaffold(
            topBar = { behavior ->
                AppBar(title = stringResource(KMR.strings.takimi_debug_title), scrollBehavior = behavior)
            },
        ) { padding ->
            ScrollbarLazyColumn(
                Modifier.fillMaxSize(),
                contentPadding = padding +
                    WindowInsets.navigationBars.only(WindowInsetsSides.Vertical).asPaddingValues() +
                    topSmallPaddingValues,
            ) {
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(stringResource(KMR.strings.takimi_debug_find)) },
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        singleLine = true,
                    )
                }
                if (toggles.isNotEmpty()) {
                    item { Heading(stringResource(KMR.strings.takimi_debug_toggles)) }
                    items(toggles, key = { it.name }) { toggle ->
                        var checked by states.getValue(toggle)
                        TextPreferenceWidget(
                            title = stringResource(toggle.label),
                            subtitle = if (checked != toggle.default) stringResource(KMR.strings.takimi_debug_changed) else null,
                            widget = {
                                Switch(
                                    checked = checked,
                                    onCheckedChange = null,
                                    modifier = Modifier.padding(start = TrailingWidgetBuffer),
                                )
                            },
                            onPreferenceClick = { checked = !checked },
                        )
                    }
                }
                if (toggles.isEmpty() && commands.isEmpty()) {
                    item { Heading(stringResource(KMR.strings.takimi_debug_none)) }
                }
                commands.groupBy { it.changesData }.forEach { (changesData, group) ->
                    item {
                        Heading(
                            stringResource(if (changesData) KMR.strings.takimi_debug_write else KMR.strings.takimi_debug_read),
                            changesData,
                        )
                    }
                    items(group) { command ->
                        TextPreferenceWidget(
                            title = stringResource(command.title),
                            onPreferenceClick = {
                                if (command.changesData) pending = command else runCommand(command)
                            },
                        )
                    }
                }
            }
        }

        pending?.let { command ->
            AlertDialog(
                onDismissRequest = { pending = null },
                title = { Text(stringResource(command.title)) },
                text = { Text(stringResource(KMR.strings.takimi_debug_warning)) },
                dismissButton = {
                    TextButton(onClick = { pending = null }) { Text(stringResource(MR.strings.action_cancel)) }
                },
                confirmButton = {
                    TextButton(onClick = {
                        pending = null
                        runCommand(command)
                    }) {
                        Text(stringResource(KMR.strings.takimi_debug_run), color = MaterialTheme.colorScheme.error)
                    }
                },
            )
        }
        running?.let { command ->
            AlertDialog(
                onDismissRequest = {},
                title = { Text(stringResource(command.title)) },
                text = { CircularProgressIndicator() },
                confirmButton = {},
            )
        }
        result?.let { (title, message) ->
            AlertDialog(
                onDismissRequest = { result = null },
                title = { Text(title) },
                text = {
                    SelectionContainer(Modifier.verticalScroll(rememberScrollState())) { Text(message) }
                },
                confirmButton = {
                    TextButton(onClick = { result = null }) { Text(stringResource(KMR.strings.takimi_debug_close)) }
                },
            )
        }
    }

    @Composable
    private fun Heading(title: String, warning: Boolean = false) {
        Text(
            text = title,
            color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(16.dp),
        )
    }
}
// KMK <--
