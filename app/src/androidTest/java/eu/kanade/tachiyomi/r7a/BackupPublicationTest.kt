package eu.kanade.tachiyomi.r7a

import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.create.BackupCreateJob
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.BackupRotationTarget
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.openBackupOutput
import eu.kanade.tachiyomi.data.backup.restore.RestoreMutationGate
import eu.kanade.tachiyomi.data.backup.restore.restorers.MangaRestorer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

// KMK -->
class BackupPublicationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val provider = instrumentation.context.packageName

    private fun document(id: String) = DocumentsContract.buildDocumentUri("$provider.r7a.documents", id)

    private fun grants(action: String) {
        val command = "am start -W -a $action -n $provider/dev.takimisu.fixture.DocumentGrant"
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command)).use {
            it.readBytes()
        }
    }

    private fun state(id: String): String? {
        val column = arrayOf(DocumentsContract.Document.COLUMN_SUMMARY)
        return resolver.query(document(id), column, null, null, null)?.use {
            check(it.moveToFirst())
            it.getString(0)
        }
    }

    private suspend fun blockedUpload(creator: BackupCreator) = coroutineScope {
        val timeout = runCatching {
            resolver.openBackupOutput(document("blocked-write"), {}, idleMillis = 750).use { it.write(1) }
        }.exceptionOrNull()
        check(timeout is InterruptedIOException && state("blocked-write") == "cancelled")
        val writer = launch(Dispatchers.IO) { creator.backup(document("cancel-write"), BackupOptions()) }
        withTimeout(10_000) {
            while (state("cancel-write") != "waiting") delay(50)
            writer.cancelAndJoin()
        }
        check(writer.isCancelled && state("cancel-write") == "cancelled")
        val stalled = runCatching {
            resolver.openBackupOutput(document("full-pipe"), {}, idleMillis = 750).use { it.write(ByteArray(2 * 1024 * 1024)) }
        }.exceptionOrNull()
        check(stalled is InterruptedIOException)
    }

    private suspend fun publish(id: String, expected: WorkInfo.State) {
        val manager = WorkManager.getInstance(context)
        val name = "BackupCreator:manual"
        val previous = manager.getWorkInfosForUniqueWork(name).await().map { it.id }.toSet()
        check(BackupCreateJob.startNow(context, document(id), BackupOptions()))
        withTimeout(20_000) {
            var result = manager.getWorkInfosForUniqueWork(name).await().single { it.id !in previous }
            while (!result.state.isFinished) {
                delay(100)
                result = checkNotNull(manager.getWorkInfoById(result.id).await())
            }
            check(result.state == expected && !RestoreMutationGate.mutex.isLocked)
        }
    }

    private fun rotationRace() {
        val rotation = BackupRotationTarget(resolver)
        check(rotation.identity(document("previous")) == null)
        val directory = Files.createTempDirectory(context.filesDir.toPath(), "rotation-").toFile()
        try {
            val original = File(directory, "old.tachibk").apply { writeBytes(byteArrayOf(1)) }
            val uri = Uri.fromFile(original)
            val overwrite = runCatching { resolver.openBackupOutput(uri, {}).use { it.write(99) } }
            check(overwrite.exceptionOrNull() is IOException && original.readBytes().contentEquals(byteArrayOf(1)))
            check(original.setLastModified(100_000))
            val stamp = checkNotNull(rotation.identity(uri))
            val replacement = File(directory, "new.tachibk").apply { writeBytes(byteArrayOf(2)) }
            check(replacement.setLastModified(100_000))
            val other = checkNotNull(rotation.identity(Uri.fromFile(replacement)))
            check(stamp.inode != other.inode && stamp.bytes == other.bytes)
            check(stamp.modifiedSeconds == other.modifiedSeconds && stamp.modifiedNanos == other.modifiedNanos)
            var checks = 0
            val removed = rotation.remove(uri, stamp) {
                // Swap after the last stat, immediately before the atomic rename.
                if (++checks == 2) Files.move(replacement.toPath(), original.toPath(), StandardCopyOption.ATOMIC_MOVE)
            }
            check(!removed)
            val recovered = directory.listFiles().orEmpty().single()
            check(recovered.name.startsWith("recovered-") && recovered.readBytes().contentEquals(byteArrayOf(2)))
            original.writeBytes(byteArrayOf(3))
            val next = checkNotNull(rotation.identity(uri))
            checks = 0
            check(
                rotation.remove(uri, next) {
                    // An unrelated writer may reuse the original name once the old file is detached.
                    if (++checks == 3) original.writeBytes(byteArrayOf(4))
                },
            )
            check(original.readBytes().contentEquals(byteArrayOf(4)) && recovered.isFile)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun providerCommitAndRotation() = runBlocking<Unit> {
        grants("r7a.export")
        try {
            val releases = listOf(
                BackupChapter("/pinned", "One", bookmark = true, bookmarkVersion = 3),
                BackupChapter("/removed", "Two", bookmark = false, bookmarkVersion = 4),
                BackupChapter("/legacy", "Three", bookmark = true),
            )
            MangaRestorer(false).restore(BackupManga(7689123L, "/publication", "SAF", chapters = releases), emptyList())
            val creator = BackupCreator(context, false)
            creator.backup(document("previous"), BackupOptions())
            fun contents(id: String) = checkNotNull(resolver.openInputStream(document(id))).use { it.readBytes() }
            val previous = contents("previous")
            blockedUpload(creator)
            val originalProvider = checkNotNull(state("native-died"))
            publish("native-died", WorkInfo.State.FAILED)
            grants("r7a.resume")
            check(checkNotNull(state("native-died")) != originalProvider)
            val partial = contents("native-died")
            check(partial.first() == 0x1f.toByte())
            check(runCatching { BackupDecoder(context).decode(document("native-died")) }.exceptionOrNull() is IOException)
            check(runCatching { creator.backup(document("native-died"), BackupOptions()) }.exceptionOrNull() is IOException)
            check(contents("native-died").contentEquals(partial))
            check(contents("previous").contentEquals(previous))
            publish("native", WorkInfo.State.SUCCEEDED)
            for (id in listOf("previous", "native")) {
                val saved = BackupDecoder(context).decode(document(id)).backupManga.single { it.url == "/publication" }
                check(saved.chapters.size == releases.size)
                for (original in releases) {
                    val stored = saved.chapters.single { it.url == original.url }
                    check(stored.bookmark == original.bookmark && stored.bookmarkVersion == original.bookmarkVersion)
                }
            }
            rotationRace()
        } finally {
            grants("r7a.end")
        }
    }
}
// KMK <--
