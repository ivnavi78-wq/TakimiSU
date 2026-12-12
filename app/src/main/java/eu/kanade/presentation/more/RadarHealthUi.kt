package eu.kanade.presentation.more

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import eu.kanade.tachiyomi.ui.manga.SourceHealthEntry
import kotlinx.coroutines.delay

/** Refresh only on a visible health screen and only while a local pause is active. */
@Composable
internal fun rememberRadarHealthNow(entries: Map<Long, SourceHealthEntry>): Long {
    // KMK -->
    var now by remember(entries) { mutableLongStateOf(System.currentTimeMillis()) }
    // KMK <--
    LaunchedEffect(entries) {
        while (true) {
            now = System.currentTimeMillis()
            val deadline = entries.values.filter { it.isInCooldown(now) }.minOfOrNull { it.cooldownUntilMillis } ?: break
            delay((deadline - now).coerceIn(1L, 60_000L))
        }
    }
    return now
}
