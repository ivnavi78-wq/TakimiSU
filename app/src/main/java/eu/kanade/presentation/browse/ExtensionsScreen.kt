package eu.kanade.presentation.browse

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.browse.components.BaseBrowseItem
import eu.kanade.presentation.browse.components.ExtensionIcon
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.presentation.util.animateItemFastScroll
import eu.kanade.presentation.util.rememberRequestPackageInstallsPermissionState
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionUiModel
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsScreenModel
import eu.kanade.tachiyomi.ui.browse.extension.ItemGroups
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.launchRequestPackageInstallsPermission
import kotlinx.collections.immutable.persistentListOf
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.KOMIKKU_SIGNATURE
import mihon.domain.extension.model.label
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.i18n.sy.SYMR
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.FlagEmoji
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.plus

@Composable
fun ExtensionScreen(
    state: ExtensionsScreenModel.State,
    contentPadding: PaddingValues,
    searchQuery: String?,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.Untrusted) -> Unit,
    onOpenExtension: (Extension.Installed) -> Unit,
    onClickUpdateAll: () -> Unit,
    onRefresh: () -> Unit,
) {
    val navigator = LocalNavigator.currentOrThrow

    // KMK -->
    var catalog by rememberSaveable { mutableStateOf(false) }
    val groups = remember(catalog, state.items) {
        state.items.filterKeys { header ->
            val mine = header is ExtensionUiModel.Header.Resource &&
                (header.textRes == MR.strings.ext_updates_pending || header.textRes == MR.strings.ext_installed)
            catalog != mine
        }
    }
    Column(Modifier.fillMaxSize().padding(contentPadding)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
            listOf(KMR.strings.extension_segment_mine, KMR.strings.extension_segment_catalog).forEachIndexed { index, label ->
                SegmentedButton(
                    selected = catalog == (index == 1),
                    onClick = { catalog = index == 1 },
                    shape = SegmentedButtonDefaults.itemShape(index, 2),
                    icon = {},
                ) { Text(stringResource(label)) }
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            PullRefresh(refreshing = state.isRefreshing, onRefresh = onRefresh, enabled = !state.isLoading) {
                when {
                    state.isLoading -> LoadingScreen()
                    groups.isEmpty() -> EmptyScreen(
                        if (!searchQuery.isNullOrEmpty() || state.nsfwOnly) {
                            MR.strings.no_results_found
                        } else if (catalog) {
                            MR.strings.empty_screen
                        } else {
                            KMR.strings.extension_mine_empty
                        },
                        actions = persistentListOf(
                            if (catalog) {
                                EmptyScreenAction(
                                    stringRes = MR.strings.extensionStores,
                                    icon = Icons.Outlined.Settings,
                                    onClick = { navigator.push(ExtensionStoresScreen()) },
                                )
                            } else {
                                EmptyScreenAction(
                                    stringRes = KMR.strings.extension_segment_catalog,
                                    icon = Icons.Outlined.Public,
                                    onClick = { catalog = true },
                                )
                            },
                        ),
                    )
                    else -> key(catalog) {
                        ExtensionContent(
                            state = state,
                            groups = groups,
                            onLongClickItem = onLongClickItem,
                            onClickItemCancel = onClickItemCancel,
                            onOpenWebView = onOpenWebView,
                            onInstallExtension = onInstallExtension,
                            onUninstallExtension = onUninstallExtension,
                            onUpdateExtension = onUpdateExtension,
                            onTrustExtension = onTrustExtension,
                            onOpenExtension = onOpenExtension,
                        )
                    }
                }
            }
        }
        if (!catalog && state.pendingUpdates.isNotEmpty()) {
            Button(
                onClick = onClickUpdateAll,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            ) {
                Text("${stringResource(MR.strings.ext_update_all)} · ${state.pendingUpdates.size}")
            }
        }
    }
    // KMK <--
}

@Composable
private fun ExtensionContent(
    state: ExtensionsScreenModel.State,
    groups: ItemGroups,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.Untrusted) -> Unit,
    onOpenExtension: (Extension.Installed) -> Unit,
) {
    val context = LocalContext.current
    var trustState by remember { mutableStateOf<Extension.Untrusted?>(null) }
    val installGranted = rememberRequestPackageInstallsPermissionState(initialValue = true)
    // KMK -->
    val navigator = LocalNavigator.current
    // KMK <--

    // KMK -->
    var collapsed by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    // KMK <--
    FastScrollLazyColumn(
        contentPadding = PaddingValues(horizontal = 12.dp) + topSmallPaddingValues,
    ) {
        if (!installGranted && state.installer?.requiresSystemPermission == true) {
            item(key = "extension-permissions-warning") {
                WarningBanner(
                    textRes = MR.strings.ext_permission_install_apps_warning,
                    modifier = Modifier.clickable {
                        context.launchRequestPackageInstallsPermission()
                    },
                )
            }
        }

        groups.forEach { (header, items) ->
            val groupKey = when (header) {
                is ExtensionUiModel.Header.Text -> "lang:${header.text}"
                is ExtensionUiModel.Header.Resource -> "group:${header.textRes.hashCode()}"
            }
            item(contentType = "header", key = groupKey) {
                val label = when (header) {
                    is ExtensionUiModel.Header.Text -> header.text
                    is ExtensionUiModel.Header.Resource -> stringResource(header.textRes)
                }
                Surface(
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    color = Color.Transparent,
                    shape = MaterialTheme.shapes.medium,
                ) {
                    Row(
                        modifier = Modifier.clickable(enabled = items.isNotEmpty()) {
                            // KMK -->
                            collapsed = if (groupKey in collapsed) collapsed - groupKey else collapsed + groupKey
                            // KMK <--
                        }.heightIn(min = 48.dp).padding(horizontal = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (items.isNotEmpty()) {
                            Icon(if (groupKey in collapsed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null)
                        }
                        Text(
                            text = if (items.isEmpty()) label else "$label · ${items.size}",
                            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                            style = MaterialTheme.typography.header,
                        )
                        if (header is ExtensionUiModel.Header.Resource && header.textRes == KMR.strings.extensions_page_more) {
                            TextButton(onClick = { navigator?.push(ExtensionStoresScreen()) }) {
                                Text(stringResource(MR.strings.action_addExtensionStore))
                            }
                        }
                    }
                }
            }
            if (groupKey in collapsed) return@forEach
            items(
                items = items,
                contentType = { "item" },
                key = { item ->
                    when (item.extension) {
                        is Extension.Untrusted -> "extension-untrusted-${item.hashCode()}"
                        is Extension.Installed -> "extension-installed-${item.hashCode()}"
                        is Extension.Available -> "extension-available-${item.hashCode()}"
                    }
                },
            ) { item ->
                ExtensionItem(
                    modifier = Modifier.animateItemFastScroll(),
                    item = item,
                    onClickItem = {
                        when (it) {
                            is Extension.Available -> onInstallExtension(it)
                            is Extension.Installed -> onOpenExtension(it)
                            is Extension.Untrusted -> {
                                trustState = it
                            }
                        }
                    },
                    onLongClickItem = onLongClickItem,
                    onClickItemSecondaryAction = {
                        when (it) {
                            is Extension.Available -> onOpenWebView(it)
                            is Extension.Installed -> onOpenExtension(it)
                            else -> {}
                        }
                    },
                    onClickItemCancel = onClickItemCancel,
                    onClickItemAction = {
                        when (it) {
                            is Extension.Available -> onInstallExtension(it)
                            is Extension.Installed -> {
                                if (it.hasUpdate) {
                                    onUpdateExtension(it)
                                } else {
                                    onOpenExtension(it)
                                }
                            }
                            is Extension.Untrusted -> {
                                trustState = it
                            }
                        }
                    },
                )
            }
        }
    }
    if (trustState != null) {
        ExtensionTrustDialog(
            onClickConfirm = {
                onTrustExtension(trustState!!)
                trustState = null
            },
            onClickDismiss = {
                onUninstallExtension(trustState!!)
                trustState = null
            },
            onDismissRequest = {
                trustState = null
            },
        )
    }
}

@Composable
private fun ExtensionItem(
    item: ExtensionUiModel.Item,
    onClickItem: (Extension) -> Unit,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onClickItemAction: (Extension) -> Unit,
    onClickItemSecondaryAction: (Extension) -> Unit,
    modifier: Modifier = Modifier,
) {
    val (extension, installStep) = item
    BaseBrowseItem(
        modifier = modifier,
        onClickItem = { onClickItem(extension) },
        onLongClickItem = { onLongClickItem(extension) },
        icon = {
            Box(
                modifier = Modifier
                    .size(40.dp),
                contentAlignment = Alignment.Center,
            ) {
                val idle = installStep.isCompleted()
                if (!idle) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(40.dp),
                        strokeWidth = 2.dp,
                    )
                }

                val padding by animateDpAsState(targetValue = if (idle) 0.dp else 8.dp)
                ExtensionIcon(
                    extension = extension,
                    modifier = Modifier
                        .matchParentSize()
                        .padding(padding),
                )
            }
        },
        action = {
            ExtensionItemActions(
                extension = extension,
                installStep = installStep,
                onClickItemCancel = onClickItemCancel,
                onClickItemAction = onClickItemAction,
                onClickItemSecondaryAction = onClickItemSecondaryAction,
            )
        },
    ) {
        ExtensionItemContent(
            extension = extension,
            installStep = installStep,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ExtensionItemContent(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(start = MaterialTheme.padding.medium),
    ) {
        Text(
            text = extension.name,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
        )

        val context = LocalContext.current
        val language = extension.lang?.takeIf { it.isNotEmpty() }?.let {
            FlagEmoji.getEmojiLangFlag(it) + " " + LocaleHelper.getSourceDisplayName(it, context)
        }
        val installedStore = extension.storeName?.let { "@$it" } ?: "(?)"
        val updateStore = (extension as? Extension.Installed)
            ?.takeIf { it.hasUpdate }?.store?.label
        val store = when (updateStore) {
            null -> installedStore
            extension.storeName -> "@$updateStore"
            else -> "$installedStore → @$updateStore"
        }
        Text(
            text = listOfNotNull(language, extension.versionName.takeIf { it.isNotEmpty() }, store).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val warning = when {
            extension is Extension.Untrusted -> MR.strings.ext_untrusted
            extension is Extension.Installed && extension.isObsolete -> MR.strings.ext_obsolete
            extension is Extension.Installed && extension.isRedundant -> SYMR.strings.ext_redundant
            extension.isNsfw -> MR.strings.ext_nsfw_short
            else -> null
        }
        if (warning != null || (extension is Extension.Installed && !extension.isShared) || !installStep.isCompleted()) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (warning != null) {
                    Text(
                        text = stringResource(warning),
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
                if (extension is Extension.Installed && !extension.isShared) {
                    Text(
                        text = stringResource(MR.strings.ext_installer_private),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (!installStep.isCompleted()) {
                    Text(
                        text = when (installStep) {
                            InstallStep.Pending -> stringResource(MR.strings.ext_pending)
                            InstallStep.Downloading -> stringResource(MR.strings.ext_downloading)
                            InstallStep.Installing -> stringResource(MR.strings.ext_installing)
                            else -> error("Must not show non-install process text")
                        },
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionItemActions(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
    onClickItemCancel: (Extension) -> Unit = {},
    onClickItemAction: (Extension) -> Unit = {},
    onClickItemSecondaryAction: (Extension) -> Unit = {},
) {
    val isIdle = installStep.isCompleted()

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        when {
            !isIdle -> {
                IconButton(onClick = { onClickItemCancel(extension) }) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(MR.strings.action_cancel),
                    )
                }
            }
            installStep == InstallStep.Error -> {
                IconButton(onClick = { onClickItemAction(extension) }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(MR.strings.action_retry),
                    )
                }
            }
            installStep == InstallStep.Idle -> {
                when (extension) {
                    is Extension.Installed -> {
                        IconButton(onClick = { onClickItemSecondaryAction(extension) }) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(MR.strings.action_settings),
                            )
                        }

                        if (extension.hasUpdate) {
                            OutlinedButton(onClick = { onClickItemAction(extension) }) {
                                Text(stringResource(MR.strings.ext_update))
                            }
                        }
                    }
                    is Extension.Untrusted -> {
                        IconButton(onClick = { onClickItemAction(extension) }) {
                            Icon(
                                imageVector = Icons.Outlined.VerifiedUser,
                                contentDescription = stringResource(MR.strings.ext_trust),
                            )
                        }
                    }
                    is Extension.Available -> {
                        if (extension.sources.isNotEmpty()) {
                            IconButton(
                                onClick = { onClickItemSecondaryAction(extension) },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Public,
                                    contentDescription = stringResource(MR.strings.action_open_in_web_view),
                                )
                            }
                        }

                        OutlinedButton(onClick = { onClickItemAction(extension) }) {
                            Text(stringResource(MR.strings.ext_install))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionTrustDialog(
    onClickConfirm: () -> Unit,
    onClickDismiss: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.untrusted_extension))
        },
        text = {
            Text(text = stringResource(MR.strings.untrusted_extension_message))
        },
        confirmButton = {
            TextButton(onClick = onClickConfirm) {
                Text(text = stringResource(MR.strings.ext_trust))
            }
        },
        dismissButton = {
            TextButton(onClick = onClickDismiss) {
                Text(text = stringResource(MR.strings.ext_uninstall))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}

// KMK -->
@PreviewLightDark
@Composable
private fun ExtensionItemContentPreview() {
    val extAvail = Extension.Available(
        name = "Tachiyomi",
        pkgName = "com.tachiyomi.test",
        versionName = "1.2.3",
        lang = "en",
        versionCode = 1,
        libVersion = 1.0,
        isNsfw = true,
        signatureHash = "900000",
        storeName = "Komikku",
        sources = emptyList(),
        apkUrl = "Test",
        iconUrl = "",
        store = ExtensionStore("https://komikku", "Komikku", "", KOMIKKU_SIGNATURE, ExtensionStore.Contact("", ""), false, null),
    )
    val extInstalled = Extension.Installed(
        name = "Tachiyomi",
        pkgName = "com.tachiyomi.test",
        versionName = "1.2.3",
        lang = "en",
        versionCode = 1,
        libVersion = 1.0,
        isNsfw = true,
        signatureHash = "900000",
        storeName = "Komikku",
        sources = emptyList(),
        store = ExtensionStore("https://komikku", "Komikku", "", KOMIKKU_SIGNATURE, ExtensionStore.Contact("", ""), false, null),
        pkgFactory = null,
        icon = null,
        hasUpdate = false,
        isObsolete = false,
        isShared = false,
        isRedundant = false,
    )
    val extUntrusted = Extension.Untrusted(
        name = "Tachiyomi",
        pkgName = "com.tachiyomi.test",
        versionName = "1.2.3",
        lang = "en",
        versionCode = 1,
        libVersion = 1.0,
        isNsfw = true,
        signatureHash = "900000",
        storeName = "Repository",
    )

    TachiyomiPreviewTheme {
        Surface {
            Column {
                ExtensionItemContent(
                    extension = extAvail.copy(
                        storeName = "Repository extensions minion multiple languages various sources",
                    ),
                    installStep = InstallStep.Idle,
                )
                ExtensionItemContent(extension = extAvail, installStep = InstallStep.Installing)
                ExtensionItemContent(extension = extInstalled, installStep = InstallStep.Idle)
                ExtensionItemContent(
                    extension = extInstalled.copy(
                        isObsolete = true,
                    ),
                    installStep = InstallStep.Idle,
                )
                ExtensionItemContent(
                    extension = extInstalled.copy(
                        isRedundant = true,
                    ),
                    installStep = InstallStep.Idle,
                )
                ExtensionItemContent(extension = extUntrusted, installStep = InstallStep.Idle)
            }
        }
    }
}
// KMK <--
