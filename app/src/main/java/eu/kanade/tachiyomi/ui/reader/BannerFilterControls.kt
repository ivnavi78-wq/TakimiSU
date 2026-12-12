package eu.kanade.tachiyomi.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.reader.settings.ReaderControlSection
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsScreenModel
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
@Composable
internal fun BannerFilterControls(
    screenModel: ReaderSettingsScreenModel,
    prefs: PreferenceStore,
    onDismissSheet: () -> Unit,
) {
    val store = TakimiBannerFilterStore
    val enabledPref = remember { prefs.getBoolean(store.ENABLED_PREF_KEY, true) }
    val enabled by enabledPref.changes().collectAsState(initial = enabledPref.get())
    val rules by store.entries.collectAsState()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val page = screenModel.currentReaderPage()
    val group = page?.chapter?.chapter?.scanlator.orEmpty().trim()
    val total = page?.chapter?.pages?.size ?: 0
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BannerEdit?>(null) }
    var managing by remember { mutableStateOf(false) }
    var reviewed by remember { mutableStateOf<List<BannerHashEntry>?>(null) }
    val saved = stringResource(KMR.strings.takimi_banner_saved)

    fun edit(close: Boolean = false, action: suspend () -> BannerEdit) {
        if (busy) return
        busy = true
        result = null
        scope.launch {
            try {
                withIOContext { store.init(context) }
                val outcome = action()
                result = outcome
                if (outcome == BannerEdit.SAVED) {
                    screenModel.refreshBanners()
                    if (close) {
                        context.toast(saved)
                        onDismissSheet()
                    }
                }
            } finally {
                busy = false
            }
        }
    }

    val label = stringResource(KMR.strings.takimi_banner_page, (page?.index ?: -1) + 1)
    fun add(scoped: Boolean) {
        val selected = page ?: return
        val stream = selected.stream
        edit(close = true) {
            if (stream == null || selected.status !is Page.State.Ready) return@edit BannerEdit.UNAVAILABLE
            val hash = withIOContext { store.pageHash(stream) } ?: return@edit BannerEdit.UNAVAILABLE
            if (screenModel.currentReaderPage() !== selected || selected.stream !== stream ||
                selected.status !is Page.State.Ready || (scoped && !isBannerEdge(selected.index, selected.chapter.pages?.size ?: 0))
            ) {
                return@edit BannerEdit.STALE
            }
            val rule = BannerHashEntry(hash, label, scanlator = if (scoped) group else "", edgeOnly = scoped)
            withIOContext { store.addRule(rule) }
        }
    }

    val feedback = when (result) {
        BannerEdit.ALREADY_COVERED -> stringResource(KMR.strings.takimi_banner_covered)
        BannerEdit.STALE -> stringResource(KMR.strings.takimi_banner_stale)
        BannerEdit.FAILED -> stringResource(KMR.strings.takimi_banner_failed)
        BannerEdit.UNAVAILABLE -> stringResource(KMR.strings.takimi_banner_unavailable)
        BannerEdit.SAVED -> saved
        null -> null
    }
    ReaderControlSection(
        stringResource(KMR.strings.takimi_banner_title),
        stringResource(KMR.strings.takimi_banner_hint),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TakimiSheetSwitchRow(
                title = stringResource(KMR.strings.takimi_banner_switch),
                checked = enabled,
                onCheckedChange = {
                    enabledPref.set(it)
                    screenModel.refreshBanners()
                },
            )
            if (page != null) {
                if (group.isNotBlank() && isBannerEdge(page.index, total)) {
                    FilledTonalButton(onClick = { add(true) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(KMR.strings.takimi_banner_group, group))
                    }
                }
                OutlinedButton(onClick = { add(false) }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.takimi_banner_global, page.index + 1))
                }
            }
            if (rules.isNotEmpty()) {
                TextButton(onClick = { managing = true }, enabled = !busy) {
                    Text(stringResource(KMR.strings.takimi_banner_manage, rules.size))
                }
            }
            if (feedback != null && !managing) Text(feedback, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val snapshot = reviewed
    if (snapshot != null) {
        AlertDialog(
            onDismissRequest = { reviewed = null },
            title = { Text(stringResource(KMR.strings.takimi_banner_confirm, snapshot.size)) },
            text = { Text(stringResource(KMR.strings.takimi_banner_clear_hint)) },
            confirmButton = {
                TextButton(onClick = {
                    reviewed = null
                    edit { withIOContext { store.clearRules(snapshot) } }
                }) {
                    Text(stringResource(KMR.strings.takimi_banner_clear), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { reviewed = null }) { Text(stringResource(KMR.strings.takimi_banner_cancel)) }
            },
        )
    } else if (managing) {
        AlertDialog(
            onDismissRequest = { managing = false },
            title = { Text(stringResource(KMR.strings.takimi_banner_manage, rules.size)) },
            text = {
                Column {
                    LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 320.dp)) {
                        items(rules) { entry ->
                            val title = entry.label.ifBlank { stringResource(KMR.strings.takimi_banner_unnamed) }
                            val owner = entry.scanlator.ifBlank { stringResource(KMR.strings.takimi_banner_any) }
                            val where = stringResource(if (entry.edgeOnly) KMR.strings.takimi_banner_edges else KMR.strings.takimi_banner_all)
                            ListItem(
                                headlineContent = { Text(title) },
                                supportingContent = { Text("$owner · $where") },
                                trailingContent = {
                                    IconButton(
                                        onClick = { edit { withIOContext { store.removeRule(entry) } } },
                                        enabled = !busy,
                                    ) {
                                        Icon(Icons.Outlined.Delete, stringResource(KMR.strings.takimi_banner_remove, title, owner, where))
                                    }
                                },
                            )
                        }
                    }
                    if (feedback != null) Text(feedback, style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = {
                TextButton(onClick = { managing = false }) { Text(stringResource(KMR.strings.takimi_banner_done)) }
            },
            dismissButton = {
                TextButton(onClick = { reviewed = rules }, enabled = !busy && rules.isNotEmpty()) {
                    Text(stringResource(KMR.strings.takimi_banner_clear), color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
}
// KMK <--
