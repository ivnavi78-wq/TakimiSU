package eu.kanade.presentation.category.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DragHandle
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import sh.calvin.reorderable.ReorderableCollectionItemScope
import tachiyomi.domain.category.model.Category
import tachiyomi.i18n.MR
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReorderableCollectionItemScope.CategoryListItem(
    category: Category,
    first: Boolean,
    last: Boolean,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    // KMK -->
    onHide: () -> Unit,
    // KMK <--
    // TakimiSU -->
    hasActiveRule: Boolean = false,
    onEditRule: (() -> Unit)? = null,
    // TakimiSU <--
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    // KMK -->
    var expanded by remember(category.id) { mutableStateOf(false) }
    val top = if (first) 16.dp else 0.dp
    val bottom = if (last) 16.dp else 0.dp
    Surface(
        modifier = modifier.fillMaxWidth(),
        color = Color.Transparent,
        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(modifier = Modifier.weight(1f)) {
                    Row(
                        modifier = Modifier.fillMaxWidth().clickable { expanded = true }
                            .heightIn(min = 60.dp).padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Folder, contentDescription = null, tint = colors.primary)
                        Column {
                            Text(category.name, style = MaterialTheme.typography.titleMedium)
                            if (category.hidden || hasActiveRule) {
                                Text(
                                    text = when {
                                        category.hidden && hasActiveRule -> "Скрыта · Автоправило включено"
                                        category.hidden -> "Скрыта"
                                        else -> "Автоправило включено"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.onSurfaceVariant,
                                )
                            }
                        }
                    }
                    DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                        CategoryAction(stringResource(MR.strings.action_rename_category)) {
                            expanded = false
                            onRename()
                        }
                        CategoryAction(if (category.hidden) "Показать категорию" else stringResource(KMR.strings.action_hide)) {
                            expanded = false
                            onHide()
                        }
                        if (onEditRule != null) {
                            CategoryAction("Автоправило категории") {
                                expanded = false
                                onEditRule()
                            }
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(stringResource(MR.strings.action_delete), color = colors.error) },
                            onClick = {
                                expanded = false
                                onDelete()
                            },
                        )
                    }
                }
                Icon(
                    imageVector = Icons.Outlined.DragHandle,
                    contentDescription = "Изменить порядок",
                    modifier = Modifier.size(52.dp).draggableHandle().padding(14.dp),
                    tint = colors.onSurfaceVariant,
                )
            }
            if (!last) HorizontalDivider(color = colors.outlineVariant)
        }
    }
    // KMK <--
}

@Composable
private fun CategoryAction(label: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(label) }, onClick = onClick)
}
