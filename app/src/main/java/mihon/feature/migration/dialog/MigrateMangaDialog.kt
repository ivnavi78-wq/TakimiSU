package mihon.feature.migration.dialog

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.util.fastForEach
import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.rememberScreenModel
import cafe.adriel.voyager.core.screen.Screen
import eu.kanade.domain.manga.model.hasCustomCover
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update
import mihon.domain.migration.models.MigrationFlag
import mihon.domain.migration.usecases.ChapterProgressConflict
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.StaleChapterReview
import mihon.feature.common.utils.getLabel
import mihon.feature.migration.list.components.NumberedMoveDialog
import mihon.feature.migration.list.components.ReviewedTitle
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.domain.chapter.service.ChapterMoveReview
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.LabeledCheckbox
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
internal fun Screen.MigrateMangaDialog(
    current: Manga,
    target: Manga,
    onClickTitle: () -> Unit,
    onDismissRequest: () -> Unit,
    onComplete: () -> Unit = onDismissRequest,
) {
    val scope = rememberCoroutineScope()

    val screenModel = rememberScreenModel { MigrateDialogScreenModel() }
    LaunchedEffect(current, target) {
        screenModel.init(current, target)
    }
    val state by screenModel.state.collectAsState()

    if (state.isMigrated) return

    if (state.isMigrating) {
        LoadingScreen(
            modifier = Modifier.background(MaterialTheme.colorScheme.background.copy(alpha = 0.7f)),
        )
        return
    }

    // KMK -->
    var showNumbers by remember(current.id, target.id) { mutableStateOf(false) }
    val conflict = state.conflict
    if (showNumbers && conflict != null) {
        NumberedMoveDialog(
            listOf(ReviewedTitle(current.id, current.title, target.title.takeUnless { it == current.title }.orEmpty(), conflict.numbered)),
            onDismiss = { showNumbers = false },
            onConfirm = { approvals ->
                showNumbers = false
                scope.launchIO {
                    if (screenModel.migrateManga(replace = true, approval = approvals.getValue(current.id))) {
                        withUIContext { onComplete() }
                    }
                }
            },
        )
        return
    }
    // KMK <--

    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Text(text = stringResource(MR.strings.migration_dialog_what_to_include))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
            ) {
                // KMK -->
                if (conflict != null) {
                    Text(stringResource(KMR.strings.transfer_conflict, conflict.chapters, conflict.partial), color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = { showNumbers = true }) { Text(stringResource(KMR.strings.transfer_by_number)) }
                }
                if (state.stale) Text(stringResource(KMR.strings.transfer_review_changed), color = MaterialTheme.colorScheme.error)
                // KMK <--
                state.error?.let { message ->
                    Text(text = message, color = MaterialTheme.colorScheme.error)
                }
                state.applicableFlags.fastForEach { flag ->
                    LabeledCheckbox(
                        label = stringResource(flag.getLabel()),
                        checked = flag in state.selectedFlags,
                        onCheckedChange = { screenModel.toggleSelection(flag) },
                    )
                }
            }
        },
        confirmButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
            ) {
                TextButton(
                    onClick = {
                        // KMK -->
                        // Allow `migrate` mangas when using `Bulk-favorite`
                        // onDismissRequest()
                        // KMK <--
                        onClickTitle()
                    },
                ) {
                    Text(text = stringResource(MR.strings.action_show_manga))
                }

                Spacer(modifier = Modifier.weight(1f))

                TextButton(
                    onClick = {
                        scope.launchIO {
                            if (screenModel.migrateManga(replace = false)) {
                                withUIContext { onComplete() }
                            }
                        }
                    },
                ) {
                    Text(text = stringResource(MR.strings.copy))
                }
                TextButton(
                    onClick = {
                        scope.launchIO {
                            if (screenModel.migrateManga(replace = true)) {
                                withUIContext { onComplete() }
                            }
                        }
                    },
                ) {
                    Text(text = stringResource(MR.strings.migrate))
                }
            }
        },
    )
}

private class MigrateDialogScreenModel(
    val sourcePreference: SourcePreferences = Injekt.get(),
    private val coverCache: CoverCache = Injekt.get(),
    private val downloadManager: DownloadManager = Injekt.get(),
    private val migrateManga: MigrateMangaUseCase = Injekt.get(),
) : StateScreenModel<MigrateDialogScreenModel.State>(State()) {

    fun init(current: Manga, target: Manga) {
        val applicableFlags = buildList {
            MigrationFlag.entries.forEach {
                val applicable = when (it) {
                    MigrationFlag.CHAPTER -> true
                    MigrationFlag.CATEGORY -> true
                    // KMK -->
                    MigrationFlag.TRACK -> true
                    // KMK <--
                    MigrationFlag.CUSTOM_COVER -> current.hasCustomCover(coverCache)
                    MigrationFlag.NOTES -> current.notes.isNotBlank()
                    MigrationFlag.REMOVE_DOWNLOAD -> downloadManager.getDownloadCount(current) > 0
                    // KMK -->
                    MigrationFlag.EXTRA -> true
                    // KMK <--
                }
                if (applicable) add(it)
            }
        }
        val selectedFlags = sourcePreference.migrationFlags().get()
        mutableState.update {
            State(
                current = current,
                target = target,
                applicableFlags = applicableFlags,
                selectedFlags = selectedFlags,
            )
        }
    }

    fun toggleSelection(flag: MigrationFlag) {
        mutableState.update {
            val selectedFlags = it.selectedFlags.toMutableSet()
                .apply { if (contains(flag)) remove(flag) else add(flag) }
                .toSet()
            it.copy(selectedFlags = selectedFlags)
        }
    }

    // KMK -->
    suspend fun migrateManga(replace: Boolean, approval: ChapterMoveReview? = null): Boolean {
        val state = state.value
        val current = state.current ?: return false
        val target = state.target ?: return false
        if (state.isMigrating || state.isMigrated || (approval != null && approval != state.conflict?.numbered)) return false
        if (!mutableState.compareAndSet(state, state.copy(isMigrating = true, conflict = null, error = null, stale = false))) return false
        try {
            if (approval != null) {
                migrateManga.moveByNumber(current, target, state.selectedFlags, approval)
            } else {
                migrateManga(current, target, replace, state.selectedFlags)
            }
            // KMK <--
            mutableState.update { it.copy(isMigrated = true) }
            return true
        } catch (e: CancellationException) {
            throw e
            // KMK -->
        } catch (e: ChapterProgressConflict) {
            mutableState.update { it.copy(conflict = e) }
            return false
        } catch (_: StaleChapterReview) {
            mutableState.update { it.copy(stale = true) }
            return false
            // KMK <--
        } catch (e: Exception) {
            mutableState.update { it.copy(isMigrated = false, error = e.message ?: e.javaClass.simpleName) }
            return false
        } finally {
            mutableState.update { it.copy(isMigrating = false) }
        }
    }

    data class State(
        val current: Manga? = null,
        val target: Manga? = null,
        val applicableFlags: List<MigrationFlag> = emptyList(),
        val selectedFlags: Set<MigrationFlag> = emptySet(),
        val isMigrating: Boolean = false,
        val isMigrated: Boolean = false,
        val error: String? = null,
        // KMK -->
        val conflict: ChapterProgressConflict? = null,
        val stale: Boolean = false,
        // KMK <--
    )
}
