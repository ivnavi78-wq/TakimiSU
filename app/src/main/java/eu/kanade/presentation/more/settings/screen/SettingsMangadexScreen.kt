package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PeopleAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.widget.BasePreferenceWidget
import eu.kanade.presentation.more.settings.widget.PrefsHorizontalPadding
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.library.LibraryUpdateJob
import eu.kanade.tachiyomi.source.online.all.MangaDex
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import exh.md.utils.FollowStatus
import exh.md.utils.MdConstants
import exh.md.utils.MdUtil
import kotlinx.collections.immutable.toImmutableMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object SettingsMangadexScreen : SearchableSettings {
    @Suppress("unused")
    private fun readResolve(): Any = SettingsMangadexScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = SYMR.strings.pref_category_mangadex

    override fun isEnabled(): Boolean = MdUtil.getEnabledMangaDexs(Injekt.get()).isNotEmpty()

    @Composable
    override fun getPreferences(): List<Preference> {
        val sourcePreferences: SourcePreferences = remember { Injekt.get() }
        val trackPreferences: TrackPreferences = remember { Injekt.get() }
        val mdex = remember { MdUtil.getEnabledMangaDex(sourcePreferences) } ?: return emptyList()

        return listOf(
            Preference.PreferenceGroup(
                title = "Подключение",
                preferenceItems = kotlinx.collections.immutable.persistentListOf(
                    loginPreference(mdex, trackPreferences),
                    preferredMangaDexId(sourcePreferences),
                ),
            ),
            Preference.PreferenceGroup(
                title = "Перенос библиотеки",
                preferenceItems = kotlinx.collections.immutable.persistentListOf(
                    syncMangaDexIntoThis(sourcePreferences),
                    syncLibraryToMangaDex(),
                ),
            ),
        )
    }

    @Composable
    fun LogoutDialog(
        onDismissRequest: () -> Unit,
        onLogoutRequest: () -> Unit,
    ) {
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Text(text = stringResource(MR.strings.logout))
            },
            confirmButton = {
                TextButton(onClick = onLogoutRequest) {
                    Text(text = stringResource(MR.strings.logout))
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    @Composable
    fun loginPreference(
        mdex: MangaDex,
        trackPreferences: TrackPreferences,
    ): Preference.PreferenceItem.CustomPreference {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val loggedIn by remember { trackPreferences.trackToken(mdex.mdList) }.collectAsState()
        var logoutDialogOpen by remember { mutableStateOf(false) }
        if (logoutDialogOpen) {
            LogoutDialog(
                onDismissRequest = { logoutDialogOpen = false },
                onLogoutRequest = {
                    logoutDialogOpen = false
                    scope.launchIO {
                        try {
                            if (mdex.logout()) {
                                withUIContext {
                                    context.toast(MR.strings.logout_success)
                                }
                            } else {
                                withUIContext {
                                    context.toast(MR.strings.unknown_error)
                                }
                            }
                        } catch (e: Exception) {
                            logcat(LogPriority.ERROR, e) { "Logout error" }
                            withUIContext {
                                context.toast(MR.strings.unknown_error)
                            }
                        }
                    }
                },
            )
        }
        return Preference.PreferenceItem.CustomPreference(
            title = mdex.name + " Login",
            content = {
                BasePreferenceWidget(
                    title = mdex.name + " Login",
                    widget = {
                        Icon(
                            imageVector = Icons.Outlined.PeopleAlt,
                            contentDescription = null,
                            modifier = Modifier
                                .padding(start = 12.dp, end = PrefsHorizontalPadding)
                                .secondaryItemAlpha(),
                            tint = if (loggedIn.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                        )
                    },
                    subcomponent = null,
                    onClick = if (loggedIn.isNotEmpty()) {
                        {
                            logoutDialogOpen = true
                        }
                    } else {
                        {
                            context.openInBrowser(
                                // KMK -->
                                MdConstants.Login.authUrl(MdUtil.newLoginCodeVerifier(trackPreferences, mdex.mdList)),
                                // KMK <--
                                forceDefaultBrowser = true,
                            )
                        }
                    },
                )
            },
        )
    }

    @Composable
    fun preferredMangaDexId(
        sourcePreferences: SourcePreferences,
    ): Preference.PreferenceItem.ListPreference<String> {
        return Preference.PreferenceItem.ListPreference(
            preference = sourcePreferences.preferredMangaDexId(),
            entries = MdUtil.getEnabledMangaDexs(sourcePreferences)
                .associate { it.id.toString() to it.toString() }
                .toImmutableMap(),
            title = stringResource(SYMR.strings.mangadex_preffered_source),
            subtitle = stringResource(SYMR.strings.mangadex_preffered_source_summary),
        )
    }

    @Composable
    fun SyncMangaDexDialog(
        onDismissRequest: () -> Unit,
        // KMK -->
        onSelectionConfirmed: (Set<Long>) -> Unit,
        // KMK <--
    ) {
        val resources = LocalResources.current
        // KMK -->
        val items = remember(resources) {
            val labels = resources.getStringArray(R.array.md_follows_options)
            FollowStatus.entries.filterNot { it == FollowStatus.UNFOLLOWED }
                .map { it to labels[it.long.toInt()] }
        }
        var selection by rememberSaveable(
            stateSaver = listSaver<Set<Long>, Long>(save = { it.toList() }, restore = { it.toSet() }),
        ) {
            mutableStateOf(setOf(FollowStatus.READING.long, FollowStatus.RE_READING.long))
        }
        // KMK <--
        AlertDialog(
            onDismissRequest = onDismissRequest,
            title = {
                Text(text = stringResource(SYMR.strings.mangadex_sync_follows_to_library))
            },
            text = {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                ) {
                    // KMK -->
                    items.forEach { (status, followOption) ->
                        val checked = status.long in selection
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .toggleable(value = checked, role = Role.Checkbox) { selected ->
                                    selection = if (selected) selection + status.long else selection - status.long
                                }
                                .heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null,
                            )

                            Text(
                                text = followOption,
                                modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                            )
                        }
                    }
                    // KMK <--
                }
            },
            confirmButton = {
                // KMK -->
                TextButton(onClick = { onSelectionConfirmed(selection) }) {
                    Text(text = stringResource(MR.strings.action_ok))
                }
                // KMK <--
            },
            dismissButton = {
                TextButton(onClick = onDismissRequest) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }

    @Composable
    fun syncMangaDexIntoThis(sourcePreferences: SourcePreferences): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        // KMK -->
        val scope = rememberCoroutineScope()
        // KMK <--
        // KMK -->
        var dialogOpen by rememberSaveable { mutableStateOf(false) }
        // KMK <--
        if (dialogOpen) {
            SyncMangaDexDialog(
                onDismissRequest = { dialogOpen = false },
                // KMK -->
                onSelectionConfirmed = { selectedStatusIds ->
                    dialogOpen = false
                    sourcePreferences.mangadexSyncToLibraryIndexes().set(
                        selectedStatusIds.map { it.toString() }.toSet(),
                    )
                    scope.launch {
                        try {
                            if (!LibraryUpdateJob.startNow(context, target = LibraryUpdateJob.Target.SYNC_FOLLOWS)) {
                                context.toast(MR.strings.update_already_running)
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            context.toast(KMR.strings.takimi_update_start_failed)
                        }
                    }
                },
                // KMK <--
            )
        }
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.mangadex_sync_follows_to_library),
            subtitle = stringResource(SYMR.strings.mangadex_sync_follows_to_library_summary),
            onClick = { dialogOpen = true },
        )
    }

    @Composable
    fun syncLibraryToMangaDex(): Preference.PreferenceItem.TextPreference {
        val context = LocalContext.current
        // KMK -->
        val scope = rememberCoroutineScope()
        // KMK <--
        return Preference.PreferenceItem.TextPreference(
            title = stringResource(SYMR.strings.mangadex_push_favorites_to_mangadex),
            subtitle = stringResource(SYMR.strings.mangadex_push_favorites_to_mangadex_summary),
            onClick = {
                // KMK -->
                scope.launch {
                    try {
                        if (!LibraryUpdateJob.startNow(context, target = LibraryUpdateJob.Target.PUSH_FAVORITES)) {
                            context.toast(MR.strings.update_already_running)
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        context.toast(KMR.strings.takimi_update_start_failed)
                    }
                }
                // KMK <--
            },
        )
    }
}
