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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import mihon.feature.migration.list.MigrationListScreenModel
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun MigrationMangaDialog(
    onDismissRequest: () -> Unit,
    dialog: MigrationListScreenModel.Dialog.Migrate,
    onMigrate: (Boolean) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    var removeDownloads by rememberSaveable { mutableStateOf(dialog.removeDownloads) }
    val matches = dialog.matches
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
            Button(onClick = { onMigrate(removeDownloads) }, modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(if (dialog.copy) KMR.strings.migration_confirm_copy else KMR.strings.migration_confirm_move, matches.size))
            }
            if (dialog.copy) Text(stringResource(KMR.strings.migration_confirm_keep), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = onDismissRequest, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(MR.strings.migrationListScreen_migrateDialog_cancelLabel))
            }
        }
    }
}
