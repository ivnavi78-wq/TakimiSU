package eu.kanade.tachiyomi.r7a

import android.util.AtomicFile
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import mihon.domain.migration.usecases.TakimiMigrationJournal
import mihon.domain.migration.usecases.TakimiMigrationJournal.Entry
import mihon.domain.migration.usecases.TakimiMigrationJournal.Identity
import mihon.domain.migration.usecases.TakimiMigrationJournal.Stage
import java.io.File

// KMK -->
/** Each interruption has its own file so one process restart exercises every write boundary. */
internal object MigrationJournalInterruptions {
    private val json = Json { encodeDefaults = true }
    private val journal = TakimiMigrationJournal

    private data class Transition(val name: String, val previous: List<Entry>, val next: List<Entry>)

    private fun transitions() = buildList {
        var current = listOf(
            Entry(
                Identity(31, 1, "/source"), Identity(32, 2, "/destination"), true, 0, 100, true,
                operationId = "interrupted", destinationFavoriteBefore = false,
                destinationDateAddedBefore = 0, destinationDateAddedAfter = 100, originalRevision = 8,
            ),
        )
        add(Transition(Stage.PREPARING.name, emptyList(), current))
        for (stage in Stage.entries.drop(1)) {
            val revision = 12L.takeIf { stage == Stage.DESTINATION_SAVED }
            val next = checkNotNull(journal.nextCheckpoint(current, current.single(), stage, revision))
            add(Transition(stage.name, current, next))
            current = next
        }
        add(Transition("finish", current, checkNotNull(journal.withoutCheckpoint(current, current.single()))))
    }

    private fun store(base: File, transition: Transition, phase: String) =
        File(base, "journal-${transition.name}-$phase.json")

    fun seed(base: File) {
        for (change in transitions()) {
            val previous = json.encodeToString(change.previous).toByteArray()
            val next = json.encodeToString(change.next).toByteArray()
            for (phase in listOf("partial", "flushed", "published", "backup")) {
                val path = store(base, change, phase)
                check(path.createNewFile())
                path.writeBytes(previous)
                if (phase == "backup") {
                    check(path.renameTo(File(path.path + ".bak")))
                    path.writeText("[")
                    continue
                }
                val file = AtomicFile(path)
                val stream = file.startWrite()
                stream.write(next, 0, if (phase == "partial") next.size / 2 else next.size)
                stream.fd.sync()
                if (phase == "published") {
                    file.finishWrite(stream)
                } else {
                    // Close the descriptor but deliberately skip finishWrite and failWrite.
                    stream.close()
                    check(File(path.path + ".new").isFile)
                }
            }
        }
        // A first interrupted write without a committed file cannot authorize mutations.
        AtomicFile(File(base, "journal-orphan.json")).startWrite().use {
            it.write('['.code)
            it.fd.sync()
        }
    }

    fun verify(base: File) {
        check(journal.readSnapshot(File(base, "journal-absent.json")) == emptyList<Entry>())
        check(journal.readSnapshot(File(base, "journal-orphan.json")) == null)
        for (change in transitions()) {
            for (phase in listOf("partial", "flushed", "published", "backup")) {
                val path = store(base, change, phase)
                val expected = if (phase == "published") change.next else change.previous
                check(path.exists())
                repeat(2) {
                    check(journal.readSnapshot(path) == expected) { "Unexpected recovery of ${change.name} at $phase" }
                }
            }
        }
    }
}
// KMK <--
