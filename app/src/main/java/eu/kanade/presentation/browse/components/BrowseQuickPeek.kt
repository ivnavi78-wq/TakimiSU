package eu.kanade.presentation.browse.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.tachiyomi.network.LibraryCallCancellation
import eu.kanade.tachiyomi.network.MangaUpdateAccess
import eu.kanade.tachiyomi.network.serializedMangaUpdate
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.SManga
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.manga.model.Manga
import tachiyomi.presentation.core.components.Badge
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import tachiyomi.domain.manga.model.MangaCover as DomainMangaCover

object BrowseChapterCountCache {
    const val QUICK_PEEK_PREF_KEY = "takimisu_browse_quick_peek_v1"

    private val _counts = MutableStateFlow<Map<Long, Int>>(emptyMap())
    val counts: StateFlow<Map<Long, Int>> = _counts.asStateFlow()

    private val checkedDbIds = ConcurrentHashMap.newKeySet<Long>()

    fun isQuickPeekEnabled(preferenceStore: PreferenceStore = Injekt.get()): Boolean {
        return preferenceStore.getBoolean(QUICK_PEEK_PREF_KEY, true).get()
    }

    fun putCount(mangaId: Long, count: Int) {
        if (mangaId <= 0L || count <= 0) return
        if (checkedDbIds.size > 500) checkedDbIds.clear()
        checkedDbIds.add(mangaId)
        _counts.update { cur ->
            if (cur[mangaId] == count) {
                cur
            } else if (cur.size >= 500) {
                (cur.entries.drop(cur.size - 400).associate { it.key to it.value }) + (mangaId to count)
            } else {
                cur + (mangaId to count)
            }
        }
    }

    suspend fun loadFromDbIfNeeded(mangaId: Long) {
        if (mangaId <= 0L) return
        if (checkedDbIds.size > 500) checkedDbIds.clear()
        if (!checkedDbIds.add(mangaId)) return
        val count = withContext(Dispatchers.IO) {
            runCatching {
                Injekt.get<GetChaptersByMangaId>().await(mangaId, applyFilter = false).size
            }.getOrDefault(0)
        }
        if (count > 0) {
            putCount(mangaId, count)
        }
    }
}

@Composable
internal fun BrowseChapterCountBadge(mangaId: Long, countsMap: Map<Long, Int>) {
    val count = countsMap[mangaId] ?: 0
    if (count == 0) {
        LaunchedEffect(mangaId) {
            BrowseChapterCountCache.loadFromDbIfNeeded(mangaId)
        }
    } else {
        Badge(
            text = "$count гл.",
            color = MaterialTheme.colorScheme.secondaryContainer,
            textColor = MaterialTheme.colorScheme.onSecondaryContainer,
        )
    }
}

@Composable
internal fun BrowseChapterCountBadge(mangaId: Long) {
    val counts by BrowseChapterCountCache.counts.collectAsState()
    BrowseChapterCountBadge(mangaId = mangaId, countsMap = counts)
}

private data class QuickPeekData(
    val chapterCount: Int,
    val latestChapterName: String?,
    val latestChapterDate: Long,
    val status: Int,
    val author: String?,
    val description: String?,
    val genres: List<String>,
)

private fun formatStatusRu(status: Int): String = when (status) {
    SManga.ONGOING -> "Выходит"
    SManga.COMPLETED -> "Завершено"
    SManga.PUBLISHING_FINISHED -> "Выпуск завершён"
    SManga.ON_HIATUS -> "На паузе"
    SManga.CANCELLED -> "Отменено"
    SManga.LICENSED -> "Лицензировано"
    else -> "Статус неизвестен"
}

@Composable
fun BrowseQuickPeekDialog(
    manga: Manga,
    source: Source?,
    onDismiss: () -> Unit,
    onOpen: () -> Unit,
    onToggleFavorite: () -> Unit,
    onStartSelection: () -> Unit,
) {
    var reloadKey by remember(manga.id) { mutableIntStateOf(0) }
    var isLoading by remember(manga.id) { mutableStateOf(true) }
    var errorMsg by remember(manga.id) { mutableStateOf<String?>(null) }
    var data by remember(manga.id) { mutableStateOf<QuickPeekData?>(null) }

    LaunchedEffect(manga.id, reloadKey) {
        isLoading = true
        errorMsg = null
        val localCount = withContext(Dispatchers.IO) {
            runCatching {
                Injekt.get<GetChaptersByMangaId>().await(manga.id, applyFilter = false).size
            }.getOrDefault(0)
        }
        if (source == null) {
            data = QuickPeekData(
                chapterCount = localCount,
                latestChapterName = null,
                latestChapterDate = 0L,
                status = manga.status.toInt(),
                author = manga.author,
                description = manga.description,
                genres = manga.genre.orEmpty(),
            )
            isLoading = false
            return@LaunchedEffect
        }

        val result = withContext(Dispatchers.IO) {
            withTimeoutOrNull(if (source.javaClass.name == MangaUpdateAccess.REMANGA) 60_000L else 18_000L) {
                runCatching {
                    LibraryCallCancellation.duringFetch {
                        source.serializedMangaUpdate(
                            manga = manga.toSManga(),
                            chapters = emptyList(),
                            fetchDetails = true,
                            fetchChapters = true,
                        )
                    }
                }
            }
        }

        if (result == null) {
            errorMsg = "Таймаут запроса к источнику"
            if (localCount > 0) {
                data = QuickPeekData(
                    chapterCount = localCount,
                    latestChapterName = null,
                    latestChapterDate = 0L,
                    status = manga.status.toInt(),
                    author = manga.author,
                    description = manga.description,
                    genres = manga.genre.orEmpty(),
                )
            }
        } else {
            result.onSuccess { upd ->
                val remoteManga = upd.manga
                val remoteChapters = upd.chapters
                val count = remoteChapters.size.coerceAtLeast(localCount)
                if (count > 0) {
                    BrowseChapterCountCache.putCount(manga.id, count)
                }
                val latest = remoteChapters
                    .filter { it.chapter_number > 0f }
                    .maxByOrNull { it.chapter_number }
                    ?: remoteChapters.filter { it.date_upload > 0L }.maxByOrNull { it.date_upload }
                    ?: remoteChapters.firstOrNull()
                val genres = remoteManga.genre
                    ?.split(',', ';')
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() }
                    ?.take(6)
                    ?: manga.genre.orEmpty().take(6)
                data = QuickPeekData(
                    chapterCount = count,
                    latestChapterName = latest?.name?.takeIf { it.isNotBlank() },
                    latestChapterDate = latest?.date_upload ?: 0L,
                    status = if (remoteManga.status != SManga.UNKNOWN) remoteManga.status else manga.status.toInt(),
                    author = remoteManga.author?.takeIf { it.isNotBlank() } ?: manga.author,
                    description = remoteManga.description?.takeIf { it.isNotBlank() } ?: manga.description,
                    genres = genres,
                )
            }.onFailure { err ->
                errorMsg = err.message?.take(120) ?: err::class.simpleName ?: "Ошибка загрузки"
                if (localCount > 0) {
                    data = QuickPeekData(
                        chapterCount = localCount,
                        latestChapterName = null,
                        latestChapterDate = 0L,
                        status = manga.status.toInt(),
                        author = manga.author,
                        description = manga.description,
                        genres = manga.genre.orEmpty(),
                    )
                }
            }
        }
        isLoading = false
    }

    val dateFormatter = remember { SimpleDateFormat("dd.MM.yyyy", Locale.getDefault()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                MangaCover.Book(
                    modifier = Modifier.width(64.dp),
                    data = DomainMangaCover(
                        mangaId = manga.id,
                        sourceId = manga.source,
                        isMangaFavorite = manga.favorite,
                        ogUrl = manga.thumbnailUrl,
                        lastModified = manga.coverLastModified,
                    ),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = manga.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val info = data
                    if (info != null) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "${formatStatusRu(info.status)} • ${info.chapterCount} гл.",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        if (!info.author.isNullOrBlank()) {
                            Text(
                                text = info.author,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.padding(vertical = 8.dp),
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            text = "Загружаю главы и описание...",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                if (!errorMsg.isNullOrBlank()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Ошибка: $errorMsg",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { reloadKey++ }) {
                            Text("Повторить")
                        }
                    }
                }

                val info = data
                if (info != null) {
                    if (!info.latestChapterName.isNullOrBlank()) {
                        val dateStr = if (info.latestChapterDate > 0L) {
                            " • ${dateFormatter.format(Date(info.latestChapterDate))}"
                        } else {
                            ""
                        }
                        Text(
                            text = "Последняя: ${info.latestChapterName}$dateStr",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (info.genres.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            info.genres.forEach { genre ->
                                AssistChip(
                                    onClick = {},
                                    label = { Text(genre, style = MaterialTheme.typography.labelSmall) },
                                )
                            }
                        }
                    }

                    if (!info.description.isNullOrBlank()) {
                        Text(
                            text = info.description.trim(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 8,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(onClick = {
                    onDismiss()
                    onStartSelection()
                }) {
                    Text("Выбрать")
                }
                TextButton(onClick = {
                    onDismiss()
                    onToggleFavorite()
                }) {
                    Text(if (manga.favorite) "Удалить" else "В библиотеку")
                }
                TextButton(onClick = {
                    onDismiss()
                    onOpen()
                }) {
                    Text("Открыть")
                }
            }
        },
        dismissButton = {},
    )
}
