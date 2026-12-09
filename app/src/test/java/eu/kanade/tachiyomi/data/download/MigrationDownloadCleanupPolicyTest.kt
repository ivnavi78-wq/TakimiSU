package eu.kanade.tachiyomi.data.download

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MigrationDownloadCleanupPolicyTest {
    @Test
    fun `same sanitized path and case variants block deletion`() {
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName("A_B", listOf("A_B")))
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName("Source (EN)", listOf("source (en)")))
        assertTrue(MigrationDownloadCleanupPolicy.hasExclusiveName("A_B", listOf("A_C")))
    }

    @Test
    fun `unicode equivalent names block deletion conservatively`() {
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName("Café", listOf("Cafe\u0301")))
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName("Ａ", listOf("A")))
    }

    @Test
    fun `rename blocks old and target owner aliases and existing files`() {
        assertTrue(MigrationDownloadCleanupPolicy.canRename("Old", "New", listOf("Other"), emptyList()))
        assertFalse(MigrationDownloadCleanupPolicy.canRename("Old", "New", listOf("OLD"), emptyList()))
        assertFalse(MigrationDownloadCleanupPolicy.canRename("Old", "New", listOf("new"), emptyList()))
        assertFalse(MigrationDownloadCleanupPolicy.canRename("Old", "New", emptyList(), listOf("NEW")))
        assertFalse(MigrationDownloadCleanupPolicy.canRename("Old", "New", emptyList(), listOf("old")))
        assertFalse(MigrationDownloadCleanupPolicy.canRename("Old", "OLD", emptyList(), emptyList()))
    }

    @Test
    fun `invalid and blank paths never authorize cleanup`() {
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName("(invalid)", emptyList()))
        assertFalse(MigrationDownloadCleanupPolicy.hasExclusiveName(" ", emptyList()))
        assertTrue(MigrationDownloadCleanupPolicy.hasExclusiveName("Unique", emptyList()))
    }
}
