package eu.kanade.tachiyomi.ui.reader

import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class BannerRuleTest {
    private val global = BannerHashEntry(0x70707070707070L, addedAtMillis = 1L)
    private val scoped = global.copy(scanlator = "Group", edgeOnly = true)

    @Test
    fun `deleting a reviewed rule preserves other owners and rejects an edited row`() {
        val rules = listOf(global, scoped, scoped.copy(scanlator = "Second"), scoped.copy(edgeOnly = false))
        assertEquals(listOf(rules[0], rules[2], rules[3]), rules.withoutRule(scoped))
        assertNull(rules.withoutRule(scoped.copy(label = "Edited")))
        assertFalse(global.covers(scoped))
        assertFalse(scoped.covers(global))
    }

    @Test
    fun `unknown bounds and missing owner cannot activate an edge rule`() {
        assertEquals(listOf(0, 1, 8, 9), (-1..10).filter { isBannerEdge(it, 10) })
        assertFalse(isBannerEdge(0, -1))
        assertFalse(isBannerEdge(0, 0))
        assertFalse(scoped.appliesTo(null, true))
        assertFalse(scoped.appliesTo("Other", true))
        assertFalse(scoped.appliesTo("Group", false))
        assertTrue(scoped.appliesTo(" GROUP ", true))
    }

    @Test
    fun `a global near match is a separate rule while a group has three bits of tolerance`() {
        assertFalse(global.covers(global.copy(hash = global.hash xor 1L)))
        assertTrue(scoped.covers(scoped.copy(scanlator = " group ", hash = scoped.hash xor 7L)))
        assertFalse(scoped.matchesHash(scoped.hash xor 15L))
        assertFalse(scoped.covers(scoped.copy(edgeOnly = false)))
    }

    @Test
    fun `old unscoped JSON and scoped backup retain their meaning`() {
        val restored = Json.decodeFromString<BannerHashEntry>("""{"hash":1234,"addedAtMillis":1}""")
        assertTrue(restored.appliesTo(null, false))
        assertTrue(restored.matchesHash(1234))
        assertFalse(restored.matchesHash(1235))
        assertEquals(scoped, Json.decodeFromString<BannerHashEntry>(Json.encodeToString(scoped)))
    }
}
// KMK <--
