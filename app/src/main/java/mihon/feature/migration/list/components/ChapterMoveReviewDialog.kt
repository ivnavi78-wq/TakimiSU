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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

// KMK -->
internal data class ReviewedTitle(val id: Long, val title: String, val route: String, val review: ChapterMoveReview?)

@Composable
internal fun ChapterMoveSummary(review: ChapterMoveReview) {
    val small = MaterialTheme.typography.bodySmall
    Text(stringResource(KMR.strings.transfer_preview_reads, review.keptRead, review.read, review.keptBookmarks, review.bookmarks), style = small)
    if (review.numberMatches > 0) {
        Text(stringResource(KMR.strings.transfer_preview_numbers, review.numberMatches), style = small)
    }
    review.next?.let {
        Text(stringResource(if (review.hasNext) KMR.strings.transfer_next_found else KMR.strings.transfer_next_missing, it), style = small)
    }
    if (review.missed > 0) {
        val color = MaterialTheme.colorScheme.error
        if (!review.byNumber) Text(stringResource(KMR.strings.transfer_strict_block), style = small, color = color)
        Text(stringResource(KMR.strings.transfer_gaps, review.missed, review.lostPositions), style = small, color = color)
        if (review.missingNumbers.isNotEmpty()) {
            Text(stringResource(KMR.strings.transfer_gap_examples, review.missingNumbers.joinToString()), style = small, color = color)
        }
    }
}

@Composable
internal fun NumberedMoveDialog(
    rows: List<ReviewedTitle>?,
    onDismiss: () -> Unit,
    onConfirm: (Map<Long, ChapterMoveReview>) -> Unit,
) {
    // Consent must never survive a new review or process recreation.
    val selected = remember(rows) {
        mutableStateMapOf<Long, ChapterMoveReview>().apply {
            rows?.forEach { row ->
                row.review?.takeIf { it.byNumber && it.canMove && it.missed == 0 }?.let { put(row.id, it) }
            }
        }
    }
    AdaptiveSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(KMR.strings.transfer_by_number), style = MaterialTheme.typography.headlineSmall)
            if (rows == null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else {
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    item {
                        Text(stringResource(KMR.strings.transfer_number_notice), style = MaterialTheme.typography.bodyMedium)
                    }
                    items(rows, key = { it.id }) { row ->
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(row.title, style = MaterialTheme.typography.titleMedium)
                            if (row.route.isNotBlank()) {
                                Text(row.route, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            val review = row.review
                            if (review == null || !review.byNumber) {
                                Text(stringResource(KMR.strings.transfer_preview_unavailable), color = MaterialTheme.colorScheme.error)
                            } else {
                                ChapterMoveSummary(review)
                                if (!review.canMove) {
                                    Text(stringResource(KMR.strings.transfer_no_reads), color = MaterialTheme.colorScheme.error)
                                } else if (review.missed > 0 || rows.size > 1) {
                                    val checked = row.id in selected
                                    Row(
                                        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox) {
                                            if (it) selected[row.id] = review else selected.remove(row.id)
                                        }.heightIn(min = 48.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                                        Text(
                                            stringResource(if (review.missed > 0) KMR.strings.transfer_accept_gaps else KMR.strings.transfer_select),
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
            Button(
                onClick = { if (selected.isNotEmpty()) onConfirm(selected.toMap()) },
                enabled = selected.isNotEmpty(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(KMR.strings.transfer_replace_confirm, selected.size))
            }
            TextButton(onClick = onDismiss, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(MR.strings.migrationListScreen_migrateDialog_cancelLabel))
            }
        }
    }
}
// KMK <--
