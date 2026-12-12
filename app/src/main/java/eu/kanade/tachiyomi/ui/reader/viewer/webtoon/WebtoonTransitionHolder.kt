package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import androidx.annotation.ColorInt
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.AppCompatTextView
import androidx.core.view.isNotEmpty
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderTransitionView
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Holder of the webtoon viewer that contains a chapter transition.
 */
class WebtoonTransitionHolder(
    val layout: LinearLayout,
    viewer: WebtoonViewer,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) : WebtoonBaseHolder(layout, viewer) {

    private val scope = MainScope()
    private var stateJob: Job? = null
    private var radarJob: Job? = null

    private val transitionView = ReaderTransitionView(
        context,
        // KMK -->
        seedColor = seedColor,
        // KMK <--
    )

    /**
     * View container of the current status of the transition page. Child views will be added
     * dynamically.
     */
    private var pagesContainer = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
    }

    init {
        layout.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)
        layout.orientation = LinearLayout.VERTICAL
        layout.gravity = Gravity.CENTER

        val isCompact = runCatching {
            Injekt.get<PreferenceStore>()
                .getBoolean(eu.kanade.tachiyomi.ui.reader.TakimiReaderSession.COMPACT_TRANSITION_PREF_KEY, true)
                .get()
        }.getOrDefault(true)
        val paddingVertical = if (isCompact) 20.dpToPx else 128.dpToPx
        val paddingHorizontal = if (isCompact) 16.dpToPx else 32.dpToPx
        layout.setPadding(paddingHorizontal, paddingVertical, paddingHorizontal, paddingVertical)

        val childMargins = if (isCompact) 6.dpToPx else 16.dpToPx
        val childParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(0, childMargins, 0, childMargins)
        }

        layout.addView(transitionView)
        layout.addView(pagesContainer, childParams)
    }

    /**
     * Binds the given [transition] with this view holder, subscribing to its state.
     */
    fun bind(transition: ChapterTransition) {
        // KMK --> This holder may be rebound to an end marker with no destination to observe.
        clearStatus()
        // KMK <--
        transitionView.bind(transition, viewer.downloadManager, viewer.activity.viewModel.manga)

        transition.to?.let { observeStatus(it, transition) }
    }

    /**
     * Called when the view is recycled and being added to the view pool.
     */
    // KMK -->
    override fun recycle() = clearStatus()

    private fun clearStatus() {
        stateJob?.cancel()
        stateJob = null
        radarJob?.cancel()
        radarJob = null
        pagesContainer.removeAllViews()
    }
    // KMK <--

    /**
     * Observes the status of the page list of the next/previous chapter. Whenever there's a new
     * state, the pages container is cleaned up before setting the new state.
     */
    private fun observeStatus(chapter: ReaderChapter, transition: ChapterTransition) {
        stateJob = scope.launch {
            chapter.stateFlow
                .collectLatest { state ->
                    pagesContainer.removeAllViews()
                    when (state) {
                        is ReaderChapter.State.Loading -> setLoading()
                        is ReaderChapter.State.Error -> setError(state.error, transition)
                        is ReaderChapter.State.Wait, is ReaderChapter.State.Loaded -> {
                            // No additional view is added
                        }
                    }
                    pagesContainer.isVisible = pagesContainer.isNotEmpty()
                }
        }
    }

    /**
     * Sets the loading state on the pages container.
     */
    private fun setLoading() {
        // KMK -->
        val progress = ReaderProgressIndicator(
            context = context,
            seedColor = seedColor,
        )
        // KMK <--

        val textView = AppCompatTextView(context).apply {
            wrapContent()
            text = context.stringResource(MR.strings.transition_pages_loading)
        }

        pagesContainer.addView(progress)
        pagesContainer.addView(textView)
    }

    /**
     * Sets the error state on the pages container.
     */
    private fun setError(error: Throwable, transition: ChapterTransition) {
        val textView = AppCompatTextView(context).apply {
            wrapContent()
            text = context.stringResource(MR.strings.transition_pages_error, error.message ?: "")
        }

        val retryBtn = AppCompatButton(context).apply {
            wrapContent()
            text = context.stringResource(MR.strings.action_retry)
            setOnClickListener {
                val toChapter = transition.to
                if (toChapter != null) {
                    viewer.activity.requestPreloadChapter(toChapter)
                }
            }
        }

        pagesContainer.addView(textView)
        pagesContainer.addView(retryBtn)

        val curMangaId = viewer.activity.viewModel.manga?.id ?: -1L
        val targetChId = transition.to?.chapter?.id ?: -1L
        if (curMangaId > 0L && targetChId > 0L) {
            val radarBtn = AppCompatButton(context).apply {
                wrapContent()
                text = "Найти на другом источнике (Радар)"
                setOnClickListener {
                    isEnabled = false
                    text = "Радар ищет замену..."
                    radarJob?.cancel()
                    radarJob = viewer.activity.lifecycleScope.launch {
                        val ok = eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
                            .interceptAndOpenChapterOnAlternativeSource(
                                context = context,
                                mangaId = curMangaId,
                                chapterId = targetChId,
                            )
                        if (viewer.activity.isFinishing || viewer.activity.isDestroyed) return@launch
                        if (ok) {
                            isEnabled = false
                        } else {
                            isEnabled = true
                            text = "Найти на другом источнике (Радар)"
                            context.toast("Рабочая замена на других источниках не найдена")
                        }
                    }
                }
            }
            pagesContainer.addView(radarBtn)
        }
    }
}
