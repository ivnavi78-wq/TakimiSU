package mihon.feature.migration.list.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import mihon.feature.migration.list.MigrationListScreenModel
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MigrationMangaDialog(
    onDismissRequest: () -> Unit,
    dialog: MigrationListScreenModel.Dialog.Migrate,
    // KMK -->
    previewMove: suspend (Manga, Manga, Boolean) -> ChapterMoveReview?,
    onMigrate: (Boolean, Map<Long, ChapterMoveReview>?) -> Unit,
    // KMK <--
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var removeDownloads by rememberSaveable { mutableStateOf(dialog.removeDownloads) }
    val matches = dialog.matches
    // KMK -->
    var showNumbers by remember(dialog) { mutableStateOf(dialog.numbered && !dialog.copy) }
    if (showNumbers) {
        var rows by remember(dialog) { mutableStateOf<List<ReviewedTitle>?>(null) }
        LaunchedEffect(dialog) {
            rows = matches.map { (item, target) ->
                ReviewedTitle(
                    item.manga.id,
                    item.manga.title,
                    "${item.source} → ${target.source}",
                    previewMove(item.manga, target.manga, true),
                )
            }
        }
        NumberedMoveDialog(
            rows,
            onDismiss = { showNumbers = false },
            onConfirm = { onMigrate(false, it) },
        )
        return
    }
    // KMK <--
    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                stringResource(if (dialog.copy) KMR.strings.migration_copy_heading else KMR.strings.migration_transfer_heading),
                style = MaterialTheme.typography.headlineSmall,
            )
            LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                item {
                    Text(stringResource(KMR.strings.migration_confirm_counts, matches.size, dialog.skippedCount))
                }
                items(if (expanded) matches else matches.take(2), key = { it.first.manga.id }) { (item, target) ->
                    Surface(shape = MaterialTheme.shapes.medium, color = Color.Transparent) {
                        Column(Modifier.fillMaxWidth().padding(12.dp)) {
                            Text(item.manga.title, style = MaterialTheme.typography.titleMedium)
                            if (item.manga.title != target.manga.title) Text(target.manga.title)
                            Text("${item.source} → ${target.source}", color = MaterialTheme.colorScheme.onSurfaceVariant)
                            // KMK --> Only the visible entries need a comparison in the ordinary dialog.
                            if (!dialog.copy && dialog.includesChapters) {
                                var estimate by remember(dialog) { mutableStateOf<ChapterMoveReview?>(null) }
                                LaunchedEffect(dialog) { estimate = previewMove(item.manga, target.manga, false) }
                                estimate?.let { ChapterMoveSummary(it) }
                            }
                            // KMK <--
                        }
                    }
                }
                if (matches.size > 2) {
                    item {
                        TextButton(onClick = { expanded = !expanded }) {
                            Text(
                                if (expanded) {
                                    stringResource(KMR.strings.migration_confirm_collapse)
                                } else {
                                    stringResource(KMR.strings.migration_confirm_more, matches.size - 2)
                                },
                            )
                        }
                    }
                }
                if (!dialog.copy) {
                    item {
                        Row(
                            Modifier.fillMaxWidth().toggleable(removeDownloads, role = Role.Switch) { removeDownloads = it }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(stringResource(MR.strings.migrationConfigScreen_removeDownloadsTitle), Modifier.weight(1f))
                            Switch(checked = removeDownloads, onCheckedChange = null)
                        }
                    }
                }
            }
            // KMK -->
            if (!dialog.copy) {
                TextButton(onClick = { showNumbers = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(KMR.strings.transfer_by_number))
                }
            }
            // KMK <--
            Button(onClick = { onMigrate(removeDownloads, null) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (dialog.copy) KMR.strings.migration_confirm_copy else KMR.strings.migration_confirm_move, matches.size))
            }
            if (dialog.copy) Text(stringResource(KMR.strings.migration_confirm_keep), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onDismissRequest, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(MR.strings.migrationListScreen_migrateDialog_cancelLabel))
            }
        }
    }
}
