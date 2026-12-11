package eu.kanade.tachiyomi.data.download

import android.content.Context
import android.content.SharedPreferences
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.source.online.HttpSource
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.domain.chapter.interactor.GetChapter
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

class DownloadStoreTest {

    private val entries = mutableMapOf<String, Any>()
    private val preferences = mockk<SharedPreferences> {
        every { all } answers { entries.toMutableMap() }
        every { getString(any(), null) } answers { entries[firstArg<String>()] as? String }
    }
    private val context = mockk<Context> {
        every { getSharedPreferences("active_downloads", Context.MODE_PRIVATE) } returns preferences
    }
    private val manga = Manga.create().copy(id = 11L, source = 42L)
    private val first = Chapter.create().copy(id = 7L, mangaId = 11L)
    private val second = Chapter.create().copy(id = 8L, mangaId = 11L)
    private val source = mockk<HttpSource>()
    private val sourceManager = mockk<SourceManager> {
        every { get(42L) } returns source
    }
    private val getManga = mockk<GetManga> {
        coEvery { await(11L) } returns manga
    }
    private val getChapter = mockk<GetChapter> {
        coEvery { await(7L) } returns first
        coEvery { await(8L) } returns second
    }
    private val store = DownloadStore(context, sourceManager, Json, getManga, getChapter)

    private fun saved(chapterId: Long, order: Long): String =
        """{"mangaId":11,"chapterId":$chapterId,"order":$order}"""

    // KMK -->
    @Test
    fun `reader interruption hides the live entry but a fresh store restores it in order`() = runBlocking<Unit> {
        entries["7"] = saved(7L, 1L)
        entries["8"] = saved(8L, 2L)
        val snapshot = store.restore()
        val hold = requireNotNull(store.holdForReader(snapshot.first().download))
        assertEquals(listOf(8L), store.currentEntries(snapshot).map { it.chapter.id })

        val reopened = DownloadStore(context, sourceManager, Json, getManga, getChapter)
        assertEquals(listOf(7L, 8L), reopened.currentEntries(reopened.restore()).map { it.chapter.id })
        assertEquals(listOf(7L), store.releaseReaderHolds(listOf(hold)).map { it.chapter.id })
        assertTrue(store.releaseReaderHolds(listOf(hold)).isEmpty())
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `closing a reader cannot requeue cleared or replaced entries`() {
        entries["7"] = saved(7L, 1L)
        entries["8"] = saved(8L, 2L)
        val holds = listOf(first, second).map { requireNotNull(store.holdForReader(Download(source, manga, it))) }
        entries.remove("7")
        entries["8"] = saved(8L, 3L)
        store.discardReaderHold(holds.last())
        assertTrue(store.releaseReaderHolds(holds).isEmpty())
        assertEquals(saved(8L, 3L), entries["8"])
        verify(exactly = 0) { preferences.edit() }
    }
    // KMK <--

    @Test
    fun `legacy saved queue is restored in order without modifying preferences`() = runBlocking<Unit> {
        entries["7"] = saved(7L, 2L)
        entries["8"] = saved(8L, 1L)

        val restored = store.restore()

        assertEquals(listOf(8L, 7L), restored.map { it.download.chapter.id })
        assertEquals(2, entries.size)
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `cancelled or replaced records do not return from an old restore snapshot`() = runBlocking<Unit> {
        entries["7"] = saved(7L, 1L)
        entries["8"] = saved(8L, 2L)
        val restored = store.restore()

        entries.remove("7")
        entries["8"] = saved(8L, 3L)

        assertTrue(store.currentEntries(restored).isEmpty())
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `wrong chapter owner is not restored but saved entry is retained`() = runBlocking<Unit> {
        entries["7"] = saved(7L, 1L)
        coEvery { getChapter.await(7L) } returns first.copy(mangaId = 99L)

        assertTrue(store.restore().isEmpty())
        assertTrue(store.hasDownloads(11L))
        verify(exactly = 0) { preferences.edit() }
    }

    @Test
    fun `reorder updates the visible queue in a single edit without clearing saved entries`() {
        entries["7"] = saved(7L, 9L)
        entries["8"] = saved(8L, 8L)
        entries["9"] = saved(9L, 10L)
        val encoded = mutableListOf<String>()
        val editor = mockk<SharedPreferences.Editor>(relaxed = true)
        every { preferences.edit() } returns editor
        every { editor.putString(any(), capture(encoded)) } returns editor
        val before = listOf(Download(source, manga, first), Download(source, manga, second))

        store.replaceVisible(before, before.reversed())

        val records = encoded.map { Json.parseToJsonElement(it).jsonObject }
        assertEquals(listOf(8L, 7L), records.map { it.getValue("chapterId").jsonPrimitive.long })
        assertEquals(listOf(11L, 12L), records.map { it.getValue("order").jsonPrimitive.long })
        verify(exactly = 1) { preferences.edit() }
        verify(exactly = 1) { editor.apply() }
        verify(exactly = 0) { editor.clear() }
        verify(exactly = 0) { editor.remove(any()) }
    }
}
