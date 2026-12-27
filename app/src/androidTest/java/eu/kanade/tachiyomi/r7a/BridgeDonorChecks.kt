package eu.kanade.tachiyomi.r7a

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.network.SourceRateLimiter
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.library.TakimiV21Coordinator
import eu.kanade.tachiyomi.ui.library.bridgeDownloadReadable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// KMK -->
internal suspend fun verifyBridgeDonors(
    registry: MutableStateFlow<Map<Long, Source>>,
    original: Chapter,
) = withContext(Dispatchers.IO) {
    val source = object : HttpSource() {
        override val name = "Reader donor ${System.nanoTime()}"
        override val lang = "en"
        override val baseUrl = "https://reader-donor.invalid"
        override val supportsLatest = false

        var pages = 0
        var images = 0
        var refreshes = 0
        var resolved = " "
        var detach = false

        override suspend fun getPageList(chapter: SChapter): List<Page> {
            pages++
            if (detach) registry.value = emptyMap()
            return if (chapter.url == "/switched") listOf(Page(0, "/page")) else listOf(Page(7, "/first"), Page(8))
        }

        override suspend fun getImageUrl(page: Page): String {
            check(page.index == 1)
            images++
            return resolved
        }

        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate {
            refreshes++
            error("HTTP error 429")
        }
    }
    registry.value = mapOf(source.id to source)
    val donor = Injekt.get<NetworkToLocalManga>().invoke(
        Manga.create().copy(source = source.id, url = "/reader", ogTitle = source.name),
        updateInfo = false,
    )
    val chapter = original.copy(mangaId = donor.id, url = "/by-index", read = false, lastPageRead = 1)
    val coordinator = TakimiV21Coordinator
    val cache = Injekt.get<ChapterCache>()
    // A newer reader session must invalidate a late result even when it has no pages to save.
    val race = chapter.copy(url = "/stale")
    val late = cache.verifyReplacement(race, resolveByIndex = { error("unexpected lookup") }) {
        cache.finishPageListSession(cache.beginPageListSession(race), race, null)
        listOf(Page(0, "/late"))
    }
    check(!late && runCatching { cache.getPageListFromCache(race) }.isFailure)

    check(!coordinator.canOpenReplacement(donor, chapter, source))
    check(runCatching { cache.getPageListFromCache(chapter) }.isFailure)
    // A previous reader had a valid first page, but never resolved the resume page.
    val first = chapter.copy(lastPageRead = 0)
    check(coordinator.canOpenReplacement(donor, first, source))
    check(cache.getPageListFromCache(first)[1].imageUrl == null)
    source.resolved = "${source.baseUrl}/resolved.png"
    check(coordinator.canOpenReplacement(donor, chapter, source))
    check(coordinator.canOpenReplacement(donor, chapter, source))
    check(cache.getPageListFromCache(chapter)[1].imageUrl == source.resolved)
    check(source.pages == 3 && source.images == 2)

    val switched = chapter.copy(url = "/switched", lastPageRead = 0)
    source.detach = true
    check(!coordinator.canOpenReplacement(donor, switched, source))
    source.detach = false
    registry.value = mapOf(source.id to source)
    check(coordinator.canOpenReplacement(donor, switched, source))
    check(source.pages == 5 && source.images == 2)

    check(runCatching { coordinator.refreshBridgeChapters(source, donor) }.isFailure)
    check(SourceRateLimiter.remainingCooldownMillis(source.id) > 0)
    check(runCatching { coordinator.refreshBridgeChapters(source, donor) }.isFailure)
    check(source.refreshes == 1)
    verifyBridgeDownloads()
}

private suspend fun verifyBridgeDownloads() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val root = File(context.cacheDir, "bridge-test-${System.nanoTime()}")
    suspend fun readable(file: File) = bridgeDownloadReadable(checkNotNull(UniFile.fromFile(file)), context)

    try {
        val dir = File(root, "chapter").apply { check(mkdirs()) }
        check(!readable(dir))
        val page = File(dir, "001.png")
        page.writeText("gateway error")
        check(!readable(dir))
        val cbz = File(root, "chapter.cbz")
        fun pack() {
            ZipOutputStream(cbz.outputStream()).use { zip ->
                zip.putNextEntry(ZipEntry(page.name))
                zip.write(page.readBytes())
            }
        }
        pack()
        check(!readable(cbz))
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        page.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        check(readable(dir))
        pack()
        check(readable(cbz))
    } finally {
        root.deleteRecursively()
    }
}
// KMK <--
