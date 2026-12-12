package eu.kanade.tachiyomi.r7a

import android.content.ContentValues
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import eu.kanade.tachiyomi.data.backup.writeNewDocument
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.TakimiMetadataStore
import eu.kanade.tachiyomi.ui.reader.ScanGpuPreset
import eu.kanade.tachiyomi.ui.reader.TakimiScanEnhancer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import mihon.domain.migration.usecases.MigrateMangaUseCase
import mihon.domain.migration.usecases.MigrationMetadata
import mihon.domain.migration.usecases.TakimiMigrationJournal
import mihon.domain.migration.usecases.TakimiMigrationJournal.Stage
import org.junit.Test
import tachiyomi.domain.manga.interactor.GetMangaByUrlAndSourceId
import tachiyomi.domain.manga.model.MangaUpdate
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException

// KMK -->
class TransferContractsTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val journal = TakimiMigrationJournal
    private val source = 7689123L
    private val notes = MangaNotesStore

    @Test
    fun verifyDocuments() = runBlocking {
        val resolver = context.contentResolver
        val bytes = ByteArray(49161) { (it % 239).toByte() }
        for (cancel in listOf(true, false)) {
            val uri = checkNotNull(
                resolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    ContentValues().apply {
                        put(MediaStore.MediaColumns.DISPLAY_NAME, "takimi-fixture.json")
                        put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    },
                ),
            )
            try {
                if (cancel) {
                    var checks = 0
                    val e = runCatching {
                        writeNewDocument(resolver, uri, bytes) {
                            if (++checks == 5) throw CancellationException("revoked")
                        }
                    }.exceptionOrNull()
                    check(e is CancellationException)
                    check(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.size < bytes.size)
                } else {
                    writeNewDocument(resolver, uri, bytes)
                    val again = runCatching { writeNewDocument(resolver, uri, byteArrayOf(42)) }
                    check(again.exceptionOrNull() is IOException)
                    check(checkNotNull(resolver.openInputStream(uri)).use { it.readBytes() }.contentEquals(bytes))
                }
            } finally {
                check(resolver.delete(uri, null, null) == 1)
            }
        }
    }

    @Test
    fun documentProviderFailures() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val provider = instrumentation.context.packageName
        fun document(id: String) = android.provider.DocumentsContract.buildDocumentUri("$provider.r7a.documents", id)
        fun grants(action: String) {
            val command = "am start -W -a $action -n $provider/dev.takimisu.fixture.DocumentGrant"
            android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
                it.readBytes()
            }
        }
        val resolver = context.contentResolver
        val bytes = ByteArray(65541) { (it % 247).toByte() }
        try {
            grants("r7a.export")
            writeNewDocument(resolver, document("verified"), bytes)
            for (id in listOf("short", "corrupt", "extra", "unavailable")) {
                val failure = runCatching { writeNewDocument(resolver, document(id), bytes) }
                check(failure.exceptionOrNull() is IOException) { "Provider fault accepted: $id" }
            }
            val creator = BackupCreator(context, false)
            MangaRestorer(false).restore(BackupManga(source, "/saf", "SAF"), emptyList())
            creator.backup(document("native"), BackupOptions())
            for (id in listOf("native-short", "open-failed")) {
                check(runCatching { creator.backup(document(id), BackupOptions()) }.isFailure)
            }
            val held = checkNotNull(resolver.openInputStream(document("open-failed"))).use { it.readBytes() }
            check(held.contentEquals(byteArrayOf(77)))
            check(BackupDecoder(context).decode(document("native")).backupManga.any { it.url == "/saf" })
            check(checkNotNull(resolver.openInputStream(document("verified"))).use { it.readBytes() }.contentEquals(bytes))
        } finally {
            grants("r7a.end")
        }
    }

    private suspend fun manga(url: String) = checkNotNull(Injekt.get<GetMangaByUrlAndSourceId>().await(url, source))

    @Test
    fun seedMigrationCheckpoints() = runBlocking {
        check(journal.pending().isEmpty())
        for (step in Stage.entries) {
            val key = "/migration/${step.name}"
            for (url in listOf("$key/source", "$key/target")) {
                MangaRestorer(false).restore(BackupManga(source, url, url, dateAdded = 100), emptyList())
            }
            val from = manga("$key/source")
            val to = manga("$key/target")
            val before = MigrationMetadata.load(from.id)
            notes.setNote(from.id, "ch 12")
            check(before != MigrationMetadata.current(from.id))
            TakimiMetadataStore.setRating(from.id, 6)
            val initial = MigrationMetadata.current(from.id)
            TakimiScanEnhancer.setPresetForManga(from.id, ScanGpuPreset.WARM_PAPER)
            check(initial != MigrationMetadata.current(from.id))
            var entry = TakimiMigrationJournal.Entry(
                TakimiMigrationJournal.Identity(from.id, source, from.url),
                TakimiMigrationJournal.Identity(to.id, source, to.url),
                true, 0, from.dateAdded, true, operationId = "test-${step.name}",
                destinationFavoriteBefore = true, destinationDateAddedBefore = to.dateAdded, destinationDateAddedAfter = to.dateAdded,
            )
            check(journal.begin(entry))
            for (next in Stage.entries.drop(1).take(step.ordinal)) {
                entry = checkNotNull(journal.advance(entry, next))
            }
            check(notes.migrateMangaId(from.id, to.id, replace = false))
            notes.setNote(to.id, "ch 12\n\nmanual")
            check(notes.migrateMangaId(from.id, to.id, replace = false))
            if (step == Stage.BRIDGE_SAVED || step == Stage.ORIGINAL_REMOVED) {
                check(Injekt.get<UpdateManga>().await(MangaUpdate(id = from.id, favorite = false, dateAdded = 0L)))
            }
        }
        check(journal.pending().size == Stage.entries.size)
    }

    @Test
    fun recoverMigrationCheckpoints() = runBlocking {
        val useCase = Injekt.get<MigrateMangaUseCase>()
        repeat(2) {
            useCase.recoverInterruptedMigrations()
            check(journal.pending().isEmpty())
            notes.ensureLoaded()
            for (step in Stage.entries) {
                val key = "/migration/${step.name}"
                val from = manga("$key/source")
                val to = manga("$key/target")
                check(to.favorite && from.favorite == (step != Stage.ORIGINAL_REMOVED))
                check(notes.notesMap.value[to.id] == "ch 12\n\nmanual")
                check(notes.notesMap.value[from.id] == "ch 12")
                check(TakimiMetadataStore.getRating(from.id) == 6)
                check(TakimiScanEnhancer.getPresetForManga(from.id) == ScanGpuPreset.WARM_PAPER)
            }
        }
    }
}
// KMK <--
