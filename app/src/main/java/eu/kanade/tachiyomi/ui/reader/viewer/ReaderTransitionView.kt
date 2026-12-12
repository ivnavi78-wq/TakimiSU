package eu.kanade.tachiyomi.ui.reader.viewer

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Rect
import android.util.AttributeSet
import androidx.annotation.ColorInt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.AbstractComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.reader.ChapterTransition
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.library.TakimiMarathonStore
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.library.marathonAfter
import eu.kanade.tachiyomi.ui.manga.SourceRadar
import eu.kanade.tachiyomi.ui.manga.TakimiChapterBridgeStore
import eu.kanade.tachiyomi.ui.reader.TakimiReaderSession
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.kmk.KMR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class ReaderTransitionView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    // KMK -->
    @ColorInt private val seedColor: Int? = null,
    // KMK <--
) :
    AbstractComposeView(context, attrs) {

    private var data: Data? by mutableStateOf(null)

    init {
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
    }

    fun bind(transition: ChapterTransition, downloadManager: DownloadManager, manga: Manga?) {
        data = if (manga != null) {
            Data(
                mangaId = manga.id,
                transition = transition,
                currChapterDownloaded = transition.from.pageLoader?.isLocal == true,
                goingToChapterDownloaded = manga.isLocal() ||
                    transition.to?.chapter?.let { goingToChapter ->
                        downloadManager.isChapterDownloaded(
                            chapterName = goingToChapter.name,
                            chapterScanlator = goingToChapter.scanlator,
                            chapterUrl = goingToChapter.url,
                            mangaTitle = /* SY --> */ manga.ogTitle, /* SY <-- */
                            sourceId = manga.source,
                            skipCache = true,
                        )
                    } ?: false,
            )
        } else {
            null
        }
    }

    @Composable
    override fun Content() {
        data?.let {
            // KMK -->
            val uiPreferences = Injekt.get<UiPreferences>()
            val themeCoverBased = uiPreferences.themeCoverBased().get()
            // KMK <--
            TachiyomiTheme(
                // KMK -->
                seedColor = seedColor?.let { Color(seedColor) }.takeIf { themeCoverBased },
                // KMK <--
            ) {
                CompositionLocalProvider(
                    LocalTextStyle provides MaterialTheme.typography.bodySmall,
                    LocalContentColor provides MaterialTheme.colorScheme.onBackground,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ChapterTransition(
                            transition = it.transition,
                            currChapterDownloaded = it.currChapterDownloaded,
                            goingToChapterDownloaded = it.goingToChapterDownloaded,
                        )
                        if (it.transition is eu.kanade.tachiyomi.ui.reader.model.ChapterTransition.Next &&
                            it.transition.to == null
                        ) {
                            remember {
                                SourceRadar.ensureAheadMapLoaded()
                                true
                            }
                            val matchMap by SourceRadar.matchMap.collectAsState()
                            val radarMatch = matchMap[it.mangaId]
                            if (radarMatch != null && radarMatch.aheadBy > 0) {
                                val remoteCh = if (radarMatch.remoteMaxChapter % 1.0 == 0.0) {
                                    radarMatch.remoteMaxChapter.toInt().toString()
                                } else {
                                    radarMatch.remoteMaxChapter.toString()
                                }
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.secondaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        Text(
                                            text = "⚡ Радар: на ${radarMatch.sourceName} ещё +${radarMatch.aheadBy} гл.",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = "До главы $remoteCh — откройте карточку тайтла для перехода",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                }
                            }

                            // TakimiSU v2.6a --> Marathon Up Next Card
                            val effectiveMangaId = remember(it.mangaId) {
                                TakimiChapterBridgeStore.resolvePrimaryMangaId(it.mangaId)
                            }
                            val marathonQueue by TakimiMarathonStore.queue.collectAsState()
                            val isCurrentInMarathon = remember(marathonQueue, effectiveMangaId) {
                                effectiveMangaId in marathonQueue
                            }
                            // KMK -->
                            val candidates = remember(marathonQueue, effectiveMangaId) {
                                marathonQueue.marathonAfter(effectiveMangaId)
                            }
                            val nextMarathonId = candidates.firstOrNull()
                            val boundTransition = it.transition
                            // KMK <--
                            if (nextMarathonId != null) {
                                val ctx = LocalContext.current
                                val mScope = rememberCoroutineScope()
                                // KMK -->
                                val lifecycle = LocalLifecycleOwner.current.lifecycle
                                val state by lifecycle.currentStateFlow.collectAsState()
                                // KMK <--
                                val autoScrollOn by TakimiReaderSession.autoScrollActive.collectAsState()
                                val autoScrollPaused by TakimiReaderSession.autoScrollPausedState.collectAsState()
                                val autoScrollEnded by TakimiReaderSession.autoScrollEnded.collectAsState()
                                var nextTitle by remember(nextMarathonId) { mutableStateOf<String?>(null) }
                                var countdownSec by remember(nextMarathonId) { mutableIntStateOf(-1) }
                                var autoCancelled by remember(boundTransition, nextMarathonId) { mutableStateOf(false) }
                                var jumping by remember(boundTransition, nextMarathonId) { mutableStateOf(false) }

                                LaunchedEffect(nextMarathonId) {
                                    nextTitle = withIOContext {
                                        runCatching { Injekt.get<GetManga>().await(nextMarathonId)?.title }
                                            .onFailure { if (it is CancellationException) throw it }.getOrNull()
                                    }
                                }

                                val autoNextPref = remember {
                                    Injekt.get<PreferenceStore>()
                                        .getBoolean(TakimiMarathonStore.AUTO_NEXT_ENABLED_PREF_KEY, true)
                                }
                                val autoNextPrefEnabled by autoNextPref.changes().collectAsState(initial = autoNextPref.get())

                                // KMK -->
                                fun openNextInMarathon(fromAutoCountdown: Boolean = false) {
                                    if (jumping) return
                                    val snapshot = marathonQueue
                                    val rect = Rect()
                                    fun canOpen(): Boolean {
                                        if (lifecycle.currentState != Lifecycle.State.RESUMED ||
                                            data?.transition !== boundTransition || TakimiMarathonStore.queue.value != snapshot ||
                                            !this@ReaderTransitionView.isShown || !this@ReaderTransitionView.getLocalVisibleRect(rect) ||
                                            rect.height() < 20
                                        ) {
                                            return false
                                        }
                                        return !fromAutoCountdown || (
                                            autoNextPref.get() && !autoCancelled && TakimiReaderSession.autoScrollActive.value &&
                                                TakimiReaderSession.autoScrollPausedState.value && TakimiReaderSession.autoScrollEnded.value
                                            )
                                    }
                                    if (!canOpen()) return
                                    jumping = true
                                    if (!fromAutoCountdown) autoCancelled = true
                                    mScope.launch {
                                        try {
                                            for (id in candidates) {
                                                if (!canOpen()) return@launch
                                                if (!TakimiV21Coordinator.openNextUnreadChapterForManga(ctx, id, ::canOpen)) continue
                                                if (fromAutoCountdown) {
                                                    TakimiReaderSession.markRelaunchPreserveSession(resumeAutoScroll = true)
                                                }
                                                TakimiReaderSession.clearAutoScrollEnded()
                                                if (isCurrentInMarathon) {
                                                    // Activity startup may dispose this composition before the disk write finishes.
                                                    TakimiV21Coordinator.actionScope.launch {
                                                        if (!TakimiMarathonStore.finishTitle(effectiveMangaId, snapshot)) {
                                                            ctx.applicationContext.toast(KMR.strings.takimi_marathon_failed)
                                                        }
                                                    }
                                                }
                                                return@launch
                                            }
                                            if (canOpen()) ctx.toast("В очереди Марафона не осталось непрочитанных глав")
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            ctx.toast(KMR.strings.takimi_marathon_open_failed)
                                        } finally {
                                            jumping = false
                                            countdownSec = -1
                                        }
                                    }
                                }
                                // KMK <--

                                LaunchedEffect(
                                    marathonQueue,
                                    boundTransition,
                                    nextMarathonId,
                                    isCurrentInMarathon,
                                    autoScrollOn,
                                    autoScrollPaused,
                                    autoScrollEnded,
                                    autoCancelled,
                                    autoNextPrefEnabled,
                                    state,
                                ) {
                                    if (state != Lifecycle.State.RESUMED || !isCurrentInMarathon || !autoNextPrefEnabled ||
                                        !autoScrollOn || !autoScrollPaused || !autoScrollEnded || autoCancelled
                                    ) {
                                        countdownSec = -1
                                        return@LaunchedEffect
                                    }
                                    val rect = Rect()
                                    // Ждём пока карточка реально окажется в видимой области экрана (защита от extraLayoutSpace)
                                    while (!this@ReaderTransitionView.isShown ||
                                        !this@ReaderTransitionView.getLocalVisibleRect(rect) ||
                                        rect.height() < 20
                                    ) {
                                        delay(250L)
                                    }
                                    for (sec in 3 downTo 1) {
                                        countdownSec = sec
                                        delay(1_000L)
                                    }
                                    // KMK -->
                                    if (lifecycle.currentState != Lifecycle.State.RESUMED ||
                                        !TakimiReaderSession.autoScrollEnded.value || !this@ReaderTransitionView.isShown ||
                                        !this@ReaderTransitionView.getLocalVisibleRect(rect) || rect.height() < 20
                                    ) {
                                        countdownSec = -1
                                        return@LaunchedEffect
                                    }
                                    countdownSec = 0
                                    openNextInMarathon(fromAutoCountdown = true)
                                    // KMK <--
                                }

                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                ) {
                                    Column(
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Text(
                                            text = "▶ Следующий в Марафоне",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold,
                                        )
                                        Text(
                                            text = nextTitle ?: "Загрузка...",
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        if (countdownSec > 0) {
                                            Text(
                                                text = "Автопереход через $countdownSec с...",
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                        }
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Button(
                                                enabled = !jumping,
                                                onClick = { openNextInMarathon() },
                                            ) {
                                                Text(if (jumping) "Открываю..." else "Перейти сейчас")
                                            }
                                            if (countdownSec >= 0 && !autoCancelled) {
                                                OutlinedButton(
                                                    onClick = {
                                                        autoCancelled = true
                                                        countdownSec = -1
                                                    },
                                                ) {
                                                    Text(stringResource(KMR.strings.takimi_marathon_cancel))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            // TakimiSU v2.6a <--
                        }
                    }
                }
            }
        }
    }

    private fun findParentActivity(ctx: Context): Activity? {
        var cur: Context? = ctx
        while (cur is ContextWrapper) {
            if (cur is Activity) return cur
            cur = cur.baseContext
        }
        return cur as? Activity
    }

    private data class Data(
        val mangaId: Long,
        val transition: ChapterTransition,
        val currChapterDownloaded: Boolean,
        val goingToChapterDownloaded: Boolean,
    )
}
