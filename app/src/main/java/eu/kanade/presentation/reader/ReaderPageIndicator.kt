package eu.kanade.presentation.reader

// KMK -->
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

private fun Modifier.readerLabel() = background(Color.Black.copy(alpha = 0.72f), CircleShape)
    .padding(horizontal = 9.dp, vertical = 4.dp)

@Composable
fun ReaderPageIndicator(currentPage: String, totalPages: Int, modifier: Modifier = Modifier) {
    if (currentPage.isBlank() || totalPages <= 0) return
    val description = stringResource(KMR.strings.takimi_reader_page_status, currentPage, totalPages)
    Text(
        text = "$currentPage / $totalPages",
        color = Color.White,
        style = MaterialTheme.typography.labelSmall,
        textAlign = TextAlign.Center,
        modifier = modifier.readerLabel().clearAndSetSemantics { contentDescription = description },
    )
}

/** The counter never intercepts page turns. Only the trailing playback control is clickable. */
@Composable
internal fun ReaderIdleStatus(
    page: String,
    total: Int,
    showLauncher: Boolean,
    eta: String?,
    timer: String?,
    start: () -> Unit,
    cycle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!showLauncher && (page.isBlank() || total <= 0)) return
    Layout(
        modifier = modifier.fillMaxWidth(),
        content = {
            Box { ReaderPageIndicator(page, total) }
            Box {
                if (showLauncher) {
                    val startLabel = stringResource(KMR.strings.takimi_scroll_start)
                    val text = listOfNotNull(eta, timer?.let { "⏱ $it" }).joinToString(" · ")
                    Box(
                        modifier = Modifier.combinedClickable(
                            role = Role.Button,
                            onClickLabel = startLabel,
                            onLongClickLabel = stringResource(KMR.strings.takimi_scroll_next),
                            onClick = start,
                            onLongClick = cycle,
                        ).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(
                            modifier = Modifier.readerLabel(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
                            Icon(Icons.Outlined.PlayArrow, startLabel, Modifier.size(16.dp), tint = Color.White)
                            if (text.isNotBlank()) {
                                Text(text, color = Color.White, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
                            }
                        }
                    }
                }
            }
        },
    ) { children, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val counter = children[0].measure(loose)
        val button = children[1].measure(loose)
        val width = constraints.maxWidth
        val gap = 6.dp.roundToPx()
        val end = width - button.width
        val centered = (width - counter.width) / 2
        // Prefer true centering, then move the page count just enough, then stack on very narrow panes.
        val fits = counter.width == 0 || button.width == 0 || counter.width + gap <= end
        val height = constraints.constrainHeight(
            if (fits) maxOf(48.dp.roundToPx(), button.height, counter.height) else counter.height + button.height,
        )
        layout(width, height) {
            if (fits) {
                val x = if (button.width == 0) centered else minOf(centered, end - gap - counter.width).coerceAtLeast(0)
                counter.placeRelative(x, (height - counter.height) / 2)
                button.placeRelative(end, (height - button.height) / 2)
            } else {
                counter.placeRelative(centered, 0)
                button.placeRelative(end, height - button.height)
            }
        }
    }
}
// KMK <--
