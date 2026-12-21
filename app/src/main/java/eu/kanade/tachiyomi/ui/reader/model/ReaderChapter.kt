package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.tachiyomi.data.database.models.Chapter
import eu.kanade.tachiyomi.ui.reader.loader.PageLoader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex

data class ReaderChapter(val chapter: Chapter) {

    val stateFlow = MutableStateFlow<State>(State.Wait)
    var state: State
        get() = stateFlow.value
        set(value) {
            stateFlow.value = value
        }

    val pages: List<ReaderPage>?
        get() = (state as? State.Loaded)?.pages

    @Volatile
    var pageLoader: PageLoader? = null

    var requestedPage: Int = 0

    internal val loadMutex = Mutex()
    private val ownershipLock = Any()
    private var generation = 0L
    private var references = 0

    internal data class LoadAttempt(val generation: Long, val previousLoader: PageLoader?)

    // KMK --> Only the in-progress load owns this child job, never the viewer or the reader scope.
    private var loadingJob: Job? = null

    internal fun beginLoad(job: Job? = null): LoadAttempt? = synchronized(ownershipLock) {
        if (references == 0) return@synchronized null
        if (state is State.Loaded && pageLoader?.isRecycled == false) return@synchronized null
        loadingJob = job
        // KMK <--
        val previous = pageLoader
        pageLoader = null
        state = State.Loading
        LoadAttempt(++generation, previous)
    }

    internal fun attachLoader(attempt: LoadAttempt, loader: PageLoader): Boolean = synchronized(ownershipLock) {
        if (generation != attempt.generation) return@synchronized false
        pageLoader = loader
        true
    }

    internal fun finishLoad(attempt: LoadAttempt, loader: PageLoader, pages: List<ReaderPage>, startPage: Int?): Boolean =
        synchronized(ownershipLock) {
            if (generation != attempt.generation || pageLoader !== loader || loader.isRecycled) return@synchronized false
            if (startPage != null) requestedPage = startPage
            // KMK -->
            loadingJob = null
            // KMK <--
            state = State.Loaded(pages)
            true
        }

    internal fun failLoad(attempt: LoadAttempt, error: Throwable) {
        synchronized(ownershipLock) {
            if (generation != attempt.generation) return
            // KMK -->
            loadingJob = null
            // KMK <--
            pageLoader = null
            state = if (error is CancellationException) State.Wait else State.Error(error)
        }
    }

    constructor(chapter: tachiyomi.domain.chapter.model.Chapter) : this(chapter.toDbChapter())

    // KMK -->
    /** Retain a foreground destination until the viewer takes ownership, including cancellation on Main. */
    internal suspend fun <T> withLoadReference(block: suspend () -> T): T {
        ref()
        try {
            return block()
        } finally {
            unref()
        }
    }
    // KMK <--

    fun ref() {
        synchronized(ownershipLock) { references++ }
    }

    fun unref() {
        // KMK -->
        val pending: Job?
        val retired = synchronized(ownershipLock) {
            references--
            if (references != 0) return
            generation++
            pending = loadingJob
            loadingJob = null
            // KMK <--
            // During initialization the load attempt owns cleanup. Closing an archive
            // here could race with getPages() or close the same reader twice.
            val loader = pageLoader.takeUnless { state == State.Loading }
            pageLoader = null
            state = State.Wait
            loader
        }
        // KMK --> Cancel outside the lock. A socket or extension callback may run synchronously.
        pending?.cancel()
        // KMK <--
        retired?.recycle()
    }

    sealed interface State {
        data object Wait : State
        data object Loading : State
        data class Error(val error: Throwable) : State
        data class Loaded(val pages: List<ReaderPage>) : State
    }
}
