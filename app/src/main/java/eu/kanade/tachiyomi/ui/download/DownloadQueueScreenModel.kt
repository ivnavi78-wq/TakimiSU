package eu.kanade.tachiyomi.ui.download

import cafe.adriel.voyager.core.model.ScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

// KMK -->
data class QueueSections(
    val active: List<Download> = emptyList(),
    val waiting: List<Download> = emptyList(),
    val failed: List<Download> = emptyList(),
    val sourceCount: Int = 0,
) {
    val count get() = active.size + waiting.size + failed.size
}

class DownloadQueueScreenModel(
    private val downloadManager: DownloadManager = Injekt.get(),
    private val navigator: Navigator? = null,
) : ScreenModel {
    val state = downloadManager.queueState.flatMapLatest { queue ->
        if (queue.isEmpty()) return@flatMapLatest flowOf(QueueSections())
        combine(queue.map { it.statusFlow }) { states ->
            val active = mutableListOf<Download>()
            val waiting = mutableListOf<Download>()
            val failed = mutableListOf<Download>()
            queue.forEachIndexed { index, download ->
                when (states[index]) {
                    Download.State.DOWNLOADING -> active.add(download)
                    Download.State.ERROR -> failed.add(download)
                    Download.State.DOWNLOADED -> Unit
                    else -> waiting.add(download)
                }
            }
            val sources = (active.asSequence() + waiting + failed).map { it.source.id }.distinct().count()
            QueueSections(active, waiting, failed, sources)
        }
    }.stateIn(screenModelScope, SharingStarted.WhileSubscribed(5000), QueueSections())

    val isDownloaderRunning = downloadManager.isDownloaderRunning
        .stateIn(screenModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun startDownloads() = downloadManager.startDownloads()
    fun pauseDownloads() = downloadManager.pauseDownloads()
    fun clearQueue() = downloadManager.clearQueue()

    fun <R : Comparable<R>> reorderQueue(selector: (Download) -> R, reverse: Boolean) {
        val order = compareBy(selector)
        downloadManager.reorderQueue(downloadManager.queueState.value.sortedWith(if (reverse) order.reversed() else order))
    }

    fun move(download: Download, series: Boolean, toTop: Boolean) {
        val queue = downloadManager.queueState.value
        if (queue.none { it === download }) return
        val (selected, rest) = queue.partition { if (series) it.manga.id == download.manga.id else it === download }
        downloadManager.reorderQueue(if (toTop) selected + rest else rest + selected)
    }

    fun applyDrag(order: List<Download>) {
        // Only change the slots represented by this section. Keep newly queued chapters in place.
        val current = downloadManager.queueState.value
        val live = current.associateBy { it.chapter.id }
        val moved = order.filter { live[it.chapter.id] === it && it.status == Download.State.QUEUE }
        val ids = moved.mapTo(mutableSetOf()) { it.chapter.id }
        val iterator = moved.iterator()
        downloadManager.reorderQueue(current.map { if (it.chapter.id in ids) iterator.next() else it })
    }

    fun cancel(download: Download, series: Boolean) {
        val queue = downloadManager.queueState.value
        downloadManager.cancelQueuedDownloads(queue.filter { if (series) it.manga.id == download.manga.id else it === download })
    }

    fun showManga(download: Download) {
        navigator?.push(MangaScreen(download.manga.id))
    }
}
// KMK <--
