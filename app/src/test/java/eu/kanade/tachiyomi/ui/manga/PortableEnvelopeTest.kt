package eu.kanade.tachiyomi.ui.manga

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

// KMK -->
class PortableEnvelopeTest {
    private fun parse(value: String) = Json.parseToJsonElement(value).jsonObject

    @Test
    fun `old preferences with empty local maps are transferable`() {
        val root = parse("""{"schemaVersion":2,"prefs":{"booleans":{"x":true}},"notes":{},"scanlatorPins":[]}""")
        assertFalse(PortableEnvelope.hasPortableFields(root))
        PortableEnvelope.requireTransferable(root)
    }

    @Test
    fun `nonempty local metadata cannot disappear inside a native portable payload`() {
        for (legacy in listOf(""""notes":{"11":"note"}""", """"mangaRatings":{"11":5}""", """"pinnedMangaIds":["11"]""")) {
            val root = parse("""{"schemaVersion":2,$legacy}""")
            assertFalse(PortableEnvelope.hasPortableFields(root))
            assertThrows(IllegalArgumentException::class.java) { PortableEnvelope.requireTransferable(root) }
        }
    }

    @Test
    fun `portable markers cannot hide populated local fields`() {
        for (version in 2..3) {
            for (marker in listOf(""""mangaMeta":[]""", """"unconfirmedFrozenCount":0""")) {
                val mixed = parse("""{"schemaVersion":$version,$marker,"notes":{"11":"note"}}""")
                assertTrue(PortableEnvelope.hasPortableFields(mixed))
                assertThrows(IllegalArgumentException::class.java) { PortableEnvelope.requireTransferable(mixed) }
                val empty = parse("""{"schemaVersion":$version,$marker,"notes":{},"ratings":null,"scanlatorPins":[]}""")
                PortableEnvelope.requireTransferable(empty)
            }
        }
    }

    @Test
    fun `portable v2 is identified even if only an omission notice survived export`() {
        val root = parse("""{"schemaVersion":2,"unconfirmedFrozenCount":3}""")
        assertTrue(PortableEnvelope.hasPortableFields(root))
        PortableEnvelope.requireTransferable(root)
        assertTrue(PortableEnvelope.hasPortableFields(parse("""{"schemaVersion":2,"mangaMeta":[]}""")))
    }
}
// KMK <--
