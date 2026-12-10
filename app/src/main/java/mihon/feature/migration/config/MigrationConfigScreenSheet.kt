package mihon.feature.migration.config

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.util.fastForEach
import eu.kanade.core.util.fastFilterNot
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.presentation.components.AdaptiveSheet
import mihon.domain.migration.models.MigrationFlag
import mihon.feature.common.utils.getLabel
import tachiyomi.core.common.preference.getAndSet
import tachiyomi.core.common.preference.toggle
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.components.material.Button
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun MigrationConfigScreenSheet(
    preferences: SourcePreferences,
    onDismissRequest: () -> Unit,
    onStartMigration: (extraSearchQuery: String?) -> Unit,
    // KMK -->
    fullSettings: Boolean = true,
    isSingleEntry: Boolean = false,
    // KMK <--
) {
    var extraSearchQuery by rememberSaveable { mutableStateOf("") }
    var searchExpanded by rememberSaveable { mutableStateOf(false) }
    val migrationFlags by preferences.migrationFlags().collectAsState()
    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(top = MaterialTheme.padding.medium),
            ) {
                Text(
                    text = stringResource(KMR.strings.migration_sheet_heading),
                    style = MaterialTheme.typography.headlineSmall,
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium),
                )
                Text(
                    text = stringResource(MR.strings.migrationConfigScreen_dataToMigrateHeader),
                    style = MaterialTheme.typography.header,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = MaterialTheme.padding.extraSmall)
                        .padding(horizontal = MaterialTheme.padding.medium),
                )
                Spacer(modifier = Modifier.height(MaterialTheme.padding.extraSmall))
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MaterialTheme.padding.medium)
                        .padding(bottom = MaterialTheme.padding.extraSmall),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    MigrationFlag.entries
                        .fastFilterNot { it == MigrationFlag.REMOVE_DOWNLOAD }
                        .fastForEach { flag ->
                            val selected = flag in migrationFlags
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    preferences.migrationFlags().getAndSet { currentFlags ->
                                        if (flag in currentFlags) {
                                            currentFlags - flag
                                        } else {
                                            currentFlags + flag
                                        }
                                    }
                                },
                                label = { Text(stringResource(flag.getLabel())) },
                                leadingIcon = {
                                    if (selected) {
                                        Icon(
                                            imageVector = Icons.Outlined.Check,
                                            contentDescription = null,
                                        )
                                    }
                                },
                            )
                        }
                }
                val removeDownloads = MigrationFlag.REMOVE_DOWNLOAD in migrationFlags
                MigrationSheetSwitchItem(
                    title = stringResource(MR.strings.migrationConfigScreen_removeDownloadsTitle),
                    subtitle = "При переносе будут удалены загрузки исходного тайтла, если это разрешено условиями миграции.",
                    checked = removeDownloads,
                    destructive = true,
                    onClick = {
                        preferences.migrationFlags().getAndSet {
                            // KMK -->
                            if (MigrationFlag.REMOVE_DOWNLOAD in it) {
                                // KMK <--
                                it - MigrationFlag.REMOVE_DOWNLOAD
                            } else {
                                it + MigrationFlag.REMOVE_DOWNLOAD
                            }
                        }
                    },
                )
                MigrationSheetDividerItem()
                val migrationSmartSearchSingleEntryPref = preferences.migrationSmartSearchSingleEntry()
                val isSmartSearchSingleEntry by migrationSmartSearchSingleEntryPref.collectAsState()
                val enhanced = fullSettings && (!isSingleEntry || isSmartSearchSingleEntry)
                val hideUnmatched by preferences.migrationHideUnmatched().collectAsState()
                val hideNoUpdates by preferences.migrationHideWithoutUpdates().collectAsState()
                val deep by preferences.migrationDeepSearchMode().collectAsState()
                val prioritize by preferences.migrationPrioritizeByChapters().collectAsState()
                val activeOptions = listOfNotNull(
                    if (fullSettings && isSingleEntry && isSmartSearchSingleEntry) stringResource(KMR.strings.migration_summary_smart) else null,
                    if (enhanced && deep) stringResource(MR.strings.migrationConfigScreen_deepSearchModeTitle) else null,
                    if (enhanced && prioritize) stringResource(MR.strings.migrationConfigScreen_prioritizeByChaptersTitle) else null,
                    if (hideUnmatched) stringResource(MR.strings.migrationConfigScreen_hideUnmatchedTitle) else null,
                    if (hideNoUpdates) stringResource(MR.strings.migrationConfigScreen_hideWithoutUpdatesTitle) else null,
                    extraSearchQuery.trim().takeIf { fullSettings && it.isNotEmpty() }?.let { "«$it»" },
                )
                ListItem(
                    modifier = Modifier.padding(horizontal = MaterialTheme.padding.medium)
                        .clip(MaterialTheme.shapes.large).clickable { searchExpanded = !searchExpanded },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    leadingContent = { Icon(Icons.Outlined.Search, contentDescription = null) },
                    headlineContent = { Text(stringResource(KMR.strings.migration_search_options)) },
                    supportingContent = {
                        Text(activeOptions.joinToString(" · ").ifEmpty { stringResource(KMR.strings.migration_search_standard) })
                    },
                    trailingContent = {
                        Icon(if (searchExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore, contentDescription = null)
                    },
                )
                if (searchExpanded) {
                    if (fullSettings) {
                        OutlinedTextField(
                            value = extraSearchQuery,
                            onValueChange = { extraSearchQuery = it },
                            label = { Text(stringResource(MR.strings.migrationConfigScreen_additionalSearchQueryLabel)) },
                            supportingText = {
                                Text(stringResource(MR.strings.migrationConfigScreen_additionalSearchQuerySupportingText))
                            },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(
                                    horizontal = MaterialTheme.padding.medium,
                                    vertical = MaterialTheme.padding.extraSmall,
                                ),
                        )
                    }
                    MigrationSheetSwitchItem(
                        title = stringResource(MR.strings.migrationConfigScreen_hideUnmatchedTitle),
                        subtitle = null,
                        checked = hideUnmatched,
                        onClick = { preferences.migrationHideUnmatched().toggle() },
                    )
                    MigrationSheetSwitchItem(
                        title = stringResource(MR.strings.migrationConfigScreen_hideWithoutUpdatesTitle),
                        subtitle = stringResource(MR.strings.migrationConfigScreen_hideWithoutUpdatesSubtitle),
                        checked = hideNoUpdates,
                        onClick = { preferences.migrationHideWithoutUpdates().toggle() },
                    )
                    if (fullSettings) {
                        MigrationSheetDividerItem()
                        if (isSingleEntry) {
                            MigrationSheetSwitchItem(
                                title = stringResource(KMR.strings.migrationConfigScreen_smartSearchSingleEntryTitle),
                                subtitle = stringResource(KMR.strings.migrationConfigScreen_smartSearchSingleEntrySubtitle),
                                checked = isSmartSearchSingleEntry,
                                onClick = { migrationSmartSearchSingleEntryPref.toggle() },
                            )
                        }
                        if (enhanced) {
                            MigrationSheetWarningItem(stringResource(MR.strings.migrationConfigScreen_enhancedOptionsWarning))
                            MigrationSheetSwitchItem(
                                title = stringResource(MR.strings.migrationConfigScreen_deepSearchModeTitle),
                                subtitle = stringResource(MR.strings.migrationConfigScreen_deepSearchModeSubtitle),
                                checked = deep,
                                onClick = { preferences.migrationDeepSearchMode().toggle() },
                            )
                            MigrationSheetSwitchItem(
                                title = stringResource(MR.strings.migrationConfigScreen_prioritizeByChaptersTitle),
                                subtitle = stringResource(MR.strings.migrationConfigScreen_prioritizeByChaptersSubtitle),
                                checked = prioritize,
                                onClick = { preferences.migrationPrioritizeByChapters().toggle() },
                            )
                        }
                    }
                }
            }
            HorizontalDivider()
            Button(
                onClick = {
                    val cleanedExtraSearchQuery = extraSearchQuery.trim().ifBlank { null }
                    onStartMigration(cleanedExtraSearchQuery)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        horizontal = MaterialTheme.padding.medium,
                        vertical = MaterialTheme.padding.small,
                    ),
            ) {
                Text(
                    text = stringResource(
                        // KMK -->
                        if (!fullSettings) {
                            MR.strings.action_save
                        } else {
                            // KMK <--
                            KMR.strings.migration_start_search
                        },
                    ),
                )
            }
        }
    }
}

@Composable
private fun MigrationSheetSwitchItem(
    title: String,
    subtitle: String?,
    checked: Boolean,
    destructive: Boolean = false,
    onClick: () -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(
                text = title,
                color = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            )
        },
        leadingContent = if (destructive) {
            { Icon(Icons.Outlined.DeleteOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error) }
        } else {
            null
        },
        supportingContent = subtitle?.let { { Text(text = subtitle) } },
        trailingContent = {
            Switch(
                checked = checked,
                onCheckedChange = null,
            )
        },
        colors = ListItemDefaults.colors(
            containerColor = if (destructive) MaterialTheme.colorScheme.surfaceContainerHigh else Color.Transparent,
        ),
        modifier = (if (destructive) Modifier.padding(horizontal = MaterialTheme.padding.medium).clip(MaterialTheme.shapes.large) else Modifier)
            .toggleable(value = checked, role = Role.Switch, onValueChange = { onClick() }),
    )
}

@Composable
private fun MigrationSheetDividerItem() {
    HorizontalDivider(modifier = Modifier.padding(vertical = MaterialTheme.padding.extraSmall))
}

@Composable
private fun MigrationSheetWarningItem(
    text: String,
) {
    ListItem(
        leadingContent = {
            Icon(
                imageVector = Icons.Outlined.Warning,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        },
        headlineContent = {
            Text(
                text = text,
                color = MaterialTheme.colorScheme.error,
            )
        },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
    )
}
