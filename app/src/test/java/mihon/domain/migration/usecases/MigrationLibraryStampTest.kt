package mihon.domain.migration.usecases

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class MigrationLibraryStampTest {
    private val before = MigrationLibraryStamp(1, 2, "/fixture", true, 100, 10)

    @Test
    fun `same favorite and date with later favorite event must not match`() {
        assertNotEquals(before, before.copy(favoriteModifiedAt = 11))
        assertNotEquals(before, before.copy(favoriteModifiedAt = null))
        assertEquals(before, before.copy())
    }

    @Test
    fun `each identity and ownership field participates in equality`() {
        val changes = listOf(
            before.copy(id = 3),
            before.copy(source = 3),
            before.copy(url = "/other"),
            before.copy(favorite = false),
            before.copy(dateAdded = 101),
        )
        changes.forEach { assertNotEquals(before, it) }
    }

    @Test
    fun `newly staged destination is compared against its own saved event`() {
        val target = MigrationLibraryStamp(3, 4, "/target", false, 0, null)
        val staged = target.copy(favorite = true, dateAdded = 100, favoriteModifiedAt = 20)
        assertNotEquals(target, staged)
        assertEquals(staged, staged.copy())
        assertNotEquals(staged, staged.copy(favoriteModifiedAt = 21))
    }
}
