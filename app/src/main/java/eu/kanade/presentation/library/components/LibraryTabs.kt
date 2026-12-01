package eu.kanade.presentation.library.components

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.pager.PagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import eu.kanade.presentation.category.visualName
import eu.kanade.tachiyomi.ui.library.LibraryTab
import tachiyomi.domain.category.model.Category
import tachiyomi.presentation.core.components.material.TabText

@Composable
internal fun LibraryTabs(
    categories: List<Category>,
    pagerState: PagerState,
    getItemCountForCategory: (Category) -> Int?,
    onTabItemClick: (Int) -> Unit,
) {
    val currentPageIndex = pagerState.currentPage.coerceIn(0, categories.lastIndex.coerceAtLeast(0))
    Column(modifier = Modifier.zIndex(2f)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PrimaryScrollableTabRow(
                selectedTabIndex = currentPageIndex,
                modifier = Modifier.weight(1f),
                edgePadding = 0.dp,
                // TODO: use default when width is fixed upstream
                // https://issuetracker.google.com/issues/242879624
                divider = {},
            ) {
                categories.forEachIndexed { index, category ->
                    Tab(
                        selected = currentPageIndex == index,
                        onClick = { onTabItemClick(index) },
                        text = {
                            TabText(
                                text = category.visualName,
                                badgeCount = getItemCountForCategory(category),
                            )
                        },
                        unselectedContentColor = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }

            IconButton(onClick = { LibraryTab.requestOpenSmartShelves() }) {
                Icon(
                    imageVector = Icons.Outlined.AutoAwesome,
                    contentDescription = "Р–РёРІС‹Рµ РїРѕР»РєРё",
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        HorizontalDivider()
    }
}
