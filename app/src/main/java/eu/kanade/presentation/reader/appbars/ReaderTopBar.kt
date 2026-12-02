package eu.kanade.presentation.reader.appbars

import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Tune

import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import eu.kanade.tachiyomi.ui.reader.SleepTimerMode
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Bookmark
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import kotlinx.collections.immutable.persistentListOf
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderTopBar(
    mangaTitle: String?,
    chapterTitle: String?,
    navigateUp: () -> Unit,
    bookmarked: Boolean,
    onToggleBookmarked: () -> Unit,
    onOpenInWebView: (() -> Unit)?,
    onOpenInBrowser: (() -> Unit)?,
    onShare: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    AppBar(
        modifier = modifier,
        backgroundColor = Color.Transparent,
        title = mangaTitle,
        subtitle = chapterTitle,
        navigateUp = navigateUp,
        actions = {
            val sleepMode by TakimiReaderSession.mode.collectAsState()
            val autoScrollActive by TakimiReaderSession.autoScrollActive.collectAsState()
            val ocrActive by TakimiReaderSession.ocrActive.collectAsState()
            val toolsActive = sleepMode != SleepTimerMode.OFF || autoScrollActive
            val timerTint = if (toolsActive) MaterialTheme.colorScheme.primary else LocalContentColor.current
            val ocrTint = if (ocrActive) MaterialTheme.colorScheme.primary else LocalContentColor.current
            AppBarActions(
                actions = persistentListOf<AppBar.AppBarAction>().builder()
                    .apply {
                        // TakimiSU -->
                        add(
                            AppBar.Action(
                                title = "OCR перевод бабла (EN/KR/JP)",
                                icon = Icons.Outlined.Translate,
                                iconTint = ocrTint,
                                onClick = { TakimiReaderSession.openOcrMode() },
                            ),
                        )
                        add(
                            AppBar.Action(
                                title = "Инструменты TakimiSU",
                                icon = Icons.Outlined.Tune,
                                iconTint = timerTint,
                                onClick = { TakimiReaderSession.openDialog() },
                            ),
                        )
                        // TakimiSU <--
                        add(
                            AppBar.Action(
                                title = stringResource(
                                    if (bookmarked) {
                                        MR.strings.action_remove_bookmark
                                    } else {
                                        MR.strings.action_bookmark
                                    },
                                ),
                                icon = if (bookmarked) {
                                    Icons.Outlined.Bookmark
                                } else {
                                    Icons.Outlined.BookmarkBorder
                                },
                                onClick = onToggleBookmarked,
                            ),
                        )
                        onOpenInWebView?.let {
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_open_in_web_view),
                                    onClick = it,
                                ),
                            )
                        }
                        onOpenInBrowser?.let {
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_open_in_browser),
                                    onClick = it,
                                ),
                            )
                        }
                        onShare?.let {
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.action_share),
                                    onClick = it,
                                ),
                            )
                        }
                    }
                    .build(),
            )
        },
    )
}
