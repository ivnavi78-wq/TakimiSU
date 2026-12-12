package eu.kanade.tachiyomi.ui.reader.setting

import cafe.adriel.voyager.core.model.ScreenModel
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ReaderSettingsScreenModel(
    private val readerState: StateFlow<ReaderViewModel.State>,
    scope: CoroutineScope,
    val onChangeReadingMode: (ReadingMode) -> Unit,
    val onChangeOrientation: (ReaderOrientation) -> Unit,
    val preferences: ReaderPreferences = Injekt.get(),
) : ScreenModel {

    // KMK -->
    internal fun refreshBanners() {
        (readerState.value.viewer as? WebtoonViewer)?.forceReloadPages()
    }

    internal fun currentReaderPage(): ReaderPage? = when (val viewer = readerState.value.viewer) {
        is WebtoonViewer -> viewer.currentPage as? ReaderPage
        is PagerViewer -> viewer.currentPage as? ReaderPage
        else -> null
    }
    // KMK <--

    // KMK -->
    val modeFlow = readerState
        .map { it.modeChoice }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Lazily, readerState.value.modeChoice)
    // KMK <--

    val viewerFlow = readerState
        .map { it.viewer }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Lazily, readerState.value.viewer)

    val mangaFlow = readerState
        .map { it.manga }
        .distinctUntilChanged()
        .stateIn(scope, SharingStarted.Lazily, readerState.value.manga)
}
