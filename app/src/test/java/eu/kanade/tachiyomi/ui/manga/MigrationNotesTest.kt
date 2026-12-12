package eu.kanade.tachiyomi.ui.manga

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// KMK -->
class MigrationNotesTest {
    @Test
    fun preserveSubstringsAndMakeRetriesIdempotentAfterNewNotes() {
        val copied = mergeMigrationNotes("chapter 120", "chapter 12")
        assertEquals("chapter 120\n\nchapter 12", copied)
        val edited = "$copied\n\nnew edit"
        assertEquals(edited, mergeMigrationNotes(edited, "chapter 12"))
        assertEquals(edited, mergeMigrationNotes(edited, copied))
        assertEquals(edited, mergeMigrationNotes(edited, "new edit"))
        assertEquals(edited, mergeMigrationNotes(edited, " "))
        assertEquals(copied, mergeMigrationNotes("", copied))
    }
}
// KMK <--
