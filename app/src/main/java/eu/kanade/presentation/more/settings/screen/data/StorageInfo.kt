package eu.kanade.presentation.more.settings.screen.data

import android.text.format.Formatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.storage.DiskUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.presentation.core.components.material.padding
import java.io.File
import java.text.NumberFormat

@Composable
fun StorageInfo(
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val storages by produceState<List<StorageSnapshot>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            DiskUtil.getExternalStorages(context).map { file ->
                StorageSnapshot(
                    file = file,
                    available = DiskUtil.getAvailableStorageSpace(file),
                    total = DiskUtil.getTotalStorageSpace(file),
                )
            }
        }
    }

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        val snapshots = storages
        when {
            snapshots == null -> Text(
                "Получение данных о хранилище…",
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            snapshots.isEmpty() -> Text(
                "Доступные хранилища не найдены",
                modifier = Modifier.padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            else -> snapshots.forEach { StorageInfo(it) }
        }
    }
}

private data class StorageSnapshot(
    val file: File,
    val available: Long,
    val total: Long,
)

@Composable
private fun StorageInfo(
    snapshot: StorageSnapshot,
) {
    val context = LocalContext.current
    val (file, available, total) = snapshot
    val availableText = remember(context, available) { Formatter.formatFileSize(context, available) }
    val totalText = remember(context, total) { Formatter.formatFileSize(context, total) }

    val usedFraction = if (total > 0L && available in 0L..total) {
        (1.0 - available.toDouble() / total).toFloat()
    } else {
        null
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = "Хранилище устройства",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (usedFraction != null) {
                Text(
                    text = availableText,
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = "Свободно из $totalText",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LinearProgressIndicator(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .fillMaxWidth()
                        .height(10.dp),
                    progress = { usedFraction },
                )
                Text(
                    text = "Занято: " + Formatter.formatFileSize(context, total - available) +
                        " · " + NumberFormat.getPercentInstance().format(usedFraction.toDouble()),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                Text(
                    text = "Данные о хранилище недоступны",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = file.absolutePath,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
