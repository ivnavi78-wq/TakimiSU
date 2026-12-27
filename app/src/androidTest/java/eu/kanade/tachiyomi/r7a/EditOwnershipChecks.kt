package eu.kanade.tachiyomi.r7a

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import eu.kanade.tachiyomi.ui.manga.saveCustomEdits
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.produceIn
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import tachiyomi.data.Database
import tachiyomi.data.manga.CustomMangaRepositoryImpl
import tachiyomi.domain.manga.interactor.SetCustomMangaInfo
import tachiyomi.domain.manga.model.CustomMangaInfo
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.repository.MangaRepository
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

// KMK -->
internal class EditOwnershipChecks(private val context: Context, parent: File) {
    private val root = File(parent, "bound-edits")
    private val document = File(root, "edits.json")
    private val binding = File(root, "edits.json.owner")
    private val isolated = object : ContextWrapper(context) {
        override fun getExternalFilesDir(type: String?): File = root
    }

    private suspend fun open(owner: String? = null, alternate: Boolean = false): CustomMangaRepositoryImpl {
        val queries = Injekt.get<Database>().editReceiptQueries
        val repo = CustomMangaRepositoryImpl(
            isolated,
            secondaryProfile = { alternate },
            readOwner = {
                check(Looper.myLooper() != Looper.getMainLooper())
                owner ?: queries.readOwner().executeAsOne()
            },
            readReceipt = { queries.readReceipt().executeAsOne() },
        )
        repo.awaitReady()
        return repo
    }

    suspend fun seed() {
        check(root.mkdir())
        val legacy = """{"mangas":[{"id":13,"title":"private"}]}"""
        document.writeText(legacy)
        val repo = open()
        check(repo.getStrict(13)?.title == "private" && binding.isFile && document.readText() == legacy)
        repo.set(CustomMangaInfo(19, "temporary"))
        repo.set(CustomMangaInfo(19, null))
        check(!File(root, "edits.json.restore").exists())
    }

    suspend fun recover() {
        val bytes = document.readBytes()
        val identity = binding.readText()
        val other = (if (identity.first() == '0') "1" else "0") + identity.drop(1)
        val second = open(other, alternate = true)
        check(second.getStrict(13) == null)
        second.set(CustomMangaInfo(13, "second library"))
        check(open(other, alternate = true).getStrict(13)?.title == "second library")
        check(open().getStrict(13)?.title == "private")
        val foreign = open(other)
        check(foreign.get(13) == null && runCatching { foreign.getStrict(13) }.isFailure)
        check(foreign.nextMangaId(1) { 1 } == null)
        check(runCatching { foreign.set(CustomMangaInfo(13, "unrelated")) }.isFailure)
        check(document.readBytes().contentEquals(bytes) && binding.readText() == identity)

        // Interrupt publication of the binding before the AtomicFile rename.
        val staged = File(root, "edits.json.owner.new")
        check(binding.renameTo(staged))
        check(open(other).highestReservedId() == null && staged.readText() == identity)
        val repo = open()
        check(binding.readText() == identity && !staged.exists())
        check(repo.getStrict(13)?.title == "private" && repo.getRevisionStrict(19)?.hasEdits == false)
        check(repo.nextMangaId(1) { 1 } == 20L)

        binding.writeText("partial")
        check(runCatching { repo.set(CustomMangaInfo(13, "stale")) }.isFailure)
        check(repo.get(13) == null && open().highestReservedId() == null)
        check(binding.readText() == "partial" && document.readBytes().contentEquals(bytes))
        binding.writeText(identity)
        check(open().getStrict(13)?.title == "private")
    }

    suspend fun openScreens(original: Manga) = withTimeout(15_000) {
        val owners = Injekt.get<MangaRepository>()
        val writer = Injekt.get<SetCustomMangaInfo>()
        val detail = owners.getMangaByIdAsFlow(original.id).distinctUntilChanged().produceIn(this)
        val library = owners.getLibraryMangaAsFlow()
            .map { rows -> rows.first { it.id == original.id } }
            .distinctUntilChanged()
            .produceIn(this)
        try {
            check(detail.receive() == original && library.receive().manga == original)
            val cover = MangaCover(original.id, original.source, true, original.ogThumbnailUrl, original.coverLastModified)
            val edit = CustomMangaInfo(original.id, "private-label", thumbnailUrl = "private-cover")
            saveCustomEdits(context, writer, listOf(edit))
            val updated = detail.receive()
            check(updated.title == edit.title && updated.thumbnailUrl == edit.thumbnailUrl)
            check(updated == library.receive().manga && original.title == "original")
            check(updated.lastUpdate == original.lastUpdate && updated != original)
            check(updated.copy(favorite = false).title == "original")
            check(updated.copy(id = -1).title == "original")
            check("private-label" !in updated.toString() && "private-label" !in Json.encodeToString(updated))
            val changed = cover.copy()
            check(changed != cover && changed.url == edit.thumbnailUrl && cover.url == original.ogThumbnailUrl)
            saveCustomEdits(context, writer, listOf(CustomMangaInfo(original.id, null)))
            check(detail.receive() == original && library.receive().manga == original)
            check(updated.title == edit.title && changed.copy() == cover)
        } finally {
            detail.cancel()
            library.cancel()
        }
    }
}
// KMK <--
