package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.RadarMatch
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat

// KMK -->
private data class Finding(val title: LibraryManga, val match: RadarMatch)

@Composable
private fun findings(): List<Finding>? {
    val matches by SourceRadar.matchMap.collectAsState()
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withIOContext { SourceRadar.ensureAheadMapLoaded() }
        ready = true
    }
    if (!ready) return null
    if (matches.isEmpty()) return emptyList()
    val library by remember { Injekt.get<GetLibraryManga>().subscribe() }.collectAsState(initial = null)
    return remember(matches, library) {
        library?.asSequence()?.distinctBy { it.id }?.mapNotNull { title ->
            matches[title.id]?.takeIf { it.aheadBy > 0 }?.let { Finding(title, it) }
        }?.sortedWith(compareByDescending<Finding> { it.title.lastRead }.thenBy { it.title.manga.title }.thenBy { it.title.id })?.toList()
    }
}

@Composable
internal fun RadarFindingsPreview() {
    val entries = findings()
    val navigator = LocalNavigator.currentOrThrow
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (entries.isNullOrEmpty()) {
            Text(if (entries == null) stringResource(KMR.strings.takimi_radar_loading) else stringResource(KMR.strings.takimi_radar_empty))
        } else {
            Text(stringResource(KMR.strings.takimi_radar_count, entries.size), style = MaterialTheme.typography.titleMedium)
            entries.take(3).forEach { FindingRow(it, featured = entries.size == 1) }
            if (entries.size > 3) {
                TextButton(onClick = { navigator.push(RadarFindingsScreen) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.takimi_radar_all, entries.size))
                }
            }
        }
    }
}

internal object RadarFindingsScreen : Screen() {
    private fun readResolve(): Any = RadarFindingsScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val entries = findings()
        var query by rememberSaveable { mutableStateOf("") }
        val filtered = remember(entries, query) {
            entries.orEmpty().filter { it.title.manga.title.contains(query.trim(), ignoreCase = true) }
        }
        Scaffold(topBar = { AppBar(title = stringResource(KMR.strings.takimi_radar_title), navigateUp = navigator::pop, scrollBehavior = it) }) { padding ->
            Column(Modifier.padding(padding).padding(horizontal = 16.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    label = { Text(stringResource(KMR.strings.takimi_radar_query)) },
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                )
                LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (filtered.isEmpty()) item { Text(if (entries == null) stringResource(KMR.strings.takimi_radar_loading) else stringResource(KMR.strings.takimi_radar_no_hits)) }
                    items(filtered, key = { it.title.id }) { FindingRow(it) }
                }
            }
        }
    }
}

@Composable
private fun FindingRow(finding: Finding, featured: Boolean = false) {
    val match = finding.match
    var expanded by rememberSaveable(finding.title.id) { mutableStateOf(false) }
    val numbers = remember { NumberFormat.getNumberInstance() }
    Surface(
        onClick = { expanded = true },
        shape = MaterialTheme.shapes.medium,
        color = Color.Transparent,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(Modifier.padding(12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            MangaCover.Book(data = finding.title.manga, modifier = Modifier.width(if (featured) 64.dp else 40.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(finding.title.manga.title, style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium)
                // KMK -->
                Text("${match.sourceName} · ${numbers.format(match.currentMaxChapter)} → ${numbers.format(match.continuationEnd)}", style = MaterialTheme.typography.bodySmall)
                // KMK <--
            }
            Text("+${match.aheadBy}", color = MaterialTheme.colorScheme.primary)
        }
    }
    if (expanded) {
        val sources = (
            listOf(Triple(match.sourceId, match.sourceName, match.aheadBy)) +
                match.alternatives.filter { it.aheadBy > 0 }.sortedByDescending { it.aheadBy }.map { Triple(it.sourceId, it.sourceName, it.aheadBy) }
            )
            .distinctBy { it.first }
        AlertDialog(
            onDismissRequest = { expanded = false },
            title = { Text(finding.title.manga.title) },
            text = {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(sources, key = { it.first }) { (_, name, ahead) ->
                        Row(Modifier.fillMaxWidth()) {
                            Text(name, Modifier.weight(1f))
                            Text("+$ahead", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { expanded = false }) { Text(stringResource(MR.strings.action_close)) } },
        )
    }
}
// KMK <--
