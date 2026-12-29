package eu.kanade.tachiyomi.data.backup.restore

import eu.kanade.tachiyomi.ui.library.CategoryAutoRule
import eu.kanade.tachiyomi.ui.manga.PortableCategoryRule
import eu.kanade.tachiyomi.ui.manga.PortableFrozenRecord
import eu.kanade.tachiyomi.ui.manga.TakimiPortableTachibkSnapshot
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

// KMK -->
class PortableCategoryRestoreTest {
    @Test
    fun `portable category names follow the restored keys in all sections`() {
        val snapshot = TakimiPortableTachibkSnapshot(
            categoryRules = listOf(PortableCategoryRule("Reading", CategoryAutoRule(7))),
            frozenRecords = listOf(PortableFrozenRecord(1, "/title", listOf(" Reading "), "Frozen")),
            radarBatchCategoryNames = listOf("reading", "Unknown"),
            frozenCategoryName = "Frozen",
        )
        val result = snapshot.remapCategories(mapOf("reading" to "Reading (2)", "frozen" to "Archive"))
        assertEquals("Reading (2)", result.categoryRules.single().categoryName)
        assertEquals(listOf("Reading (2)"), result.frozenRecords.single().originalCategoryNames)
        assertEquals("Archive", result.frozenRecords.single().frozenCategoryName)
        assertEquals("Archive", result.frozenCategoryName)
        assertEquals(listOf("Reading (2)", ""), result.radarBatchCategoryNames)
        assertEquals("Reading", snapshot.categoryRules.single().categoryName)
    }
}
// KMK <--
