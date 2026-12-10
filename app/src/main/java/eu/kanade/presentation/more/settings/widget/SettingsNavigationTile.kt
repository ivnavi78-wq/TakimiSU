package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 10.dp),
    )
}

@Composable
internal fun SettingsNavigationTile(
    title: String,
    subtitle: String? = null,
    icon: ImageVector,
    onClick: () -> Unit,
    selected: Boolean = false,
    first: Boolean = true,
    last: Boolean = true,
    featured: Boolean = false,
    // KMK -->
    tonalBackground: Boolean = true,
    // KMK <--
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(
        topStart = if (first) 20.dp else 5.dp,
        topEnd = if (first) 20.dp else 5.dp,
        bottomStart = if (last) 20.dp else 5.dp,
        bottomEnd = if (last) 20.dp else 5.dp,
    )
    val foreground = when {
        selected || featured -> colors.onSecondaryContainer
        else -> colors.onSurface
    }
    // KMK -->
    Surface(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = if (last) 0.dp else 2.dp)
            .semantics { this.selected = selected },
        shape = shape,
        color = when {
            selected || featured -> colors.secondaryContainer
            tonalBackground -> colors.surfaceContainer
            else -> Color.Transparent
        },
        contentColor = foreground,
    ) {
        Row(
            modifier = Modifier.heightIn(min = if (featured) 84.dp else 56.dp)
                .padding(horizontal = 12.dp, vertical = if (featured) 12.dp else 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Box(
                modifier = Modifier.size(if (featured) 52.dp else 40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (featured) colors.primaryContainer else colors.surfaceContainerHigh),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (featured) colors.onPrimaryContainer else colors.primary,
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = if (featured) MaterialTheme.typography.titleLarge else MaterialTheme.typography.bodyLarge,
                    color = foreground,
                )
                if (!subtitle.isNullOrEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (selected || featured) foreground else colors.onSurfaceVariant,
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = if (featured || selected) foreground else colors.onSurfaceVariant,
            )
        }
    }
    // KMK <--
}
