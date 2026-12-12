package eu.kanade.tachiyomi.ui.reader

// KMK -->
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

/** Keep the reading indicators attached to the controls even if the button groups wrap. */
@Composable
internal fun BoxScope.ReaderAutoScrollControls(
    status: String,
    speed: String,
    paused: Boolean,
    barAlpha: Float,
    slower: () -> Unit,
    cycle: () -> Unit,
    faster: () -> Unit,
    togglePause: () -> Unit,
    stop: () -> Unit,
) {
    Column(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(horizontal = 8.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (status.isNotBlank()) {
            Text(
                text = status,
                textAlign = TextAlign.Center,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .background(Color.Black.copy(alpha = 0.76f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
        // Inset the painted surface without shrinking the five independent 48 dp hit targets.
        Box(modifier = Modifier.alpha(barAlpha)) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
                    .background(Color.Black.copy(alpha = 0.68f), RoundedCornerShape(18.dp)),
            )
            FlowRow(
                horizontalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = slower, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Remove, stringResource(KMR.strings.takimi_scroll_slower), tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    Text(
                        text = speed,
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(role = Role.Button, onClickLabel = stringResource(KMR.strings.takimi_scroll_next), onClick = cycle)
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .wrapContentSize()
                            .padding(horizontal = 2.dp),
                    )
                    IconButton(onClick = faster, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Add, stringResource(KMR.strings.takimi_scroll_faster), tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Row {
                    IconButton(onClick = togglePause, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = if (paused) Icons.Outlined.PlayArrow else Icons.Outlined.Pause,
                            contentDescription = stringResource(if (paused) KMR.strings.takimi_scroll_resume else KMR.strings.takimi_scroll_pause),
                            tint = Color.White,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    IconButton(onClick = stop, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Close, stringResource(KMR.strings.takimi_scroll_stop), tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
    }
}
// KMK <--
