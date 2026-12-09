package eu.kanade.presentation.more.settings

import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PreferenceScreenSearchTest {
    @Test
    fun `group navigation counts rendered headers and spacers`() {
        val preferences = listOf(
            Preference.PreferenceItem.TextPreference("disabled standalone", enabled = false),
            Preference.PreferenceGroup(
                title = "hidden group",
                enabled = false,
                preferenceItems = persistentListOf(Preference.PreferenceItem.TextPreference("hidden item")),
            ),
            Preference.PreferenceGroup(
                title = "first group",
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference("disabled item", enabled = false),
                    Preference.PreferenceItem.TextPreference("first item"),
                ),
            ),
            Preference.PreferenceGroup(
                title = "second group",
                preferenceItems = persistentListOf(Preference.PreferenceItem.TextPreference("second item")),
            ),
        )

        assertEquals(1, preferences.findHighlightedIndex("first group"))
        assertEquals(3, preferences.findHighlightedIndex("first item"))
        assertEquals(5, preferences.findHighlightedIndex("second group"))
        assertEquals(6, preferences.findHighlightedIndex("second item"))
        assertEquals(-1, preferences.findHighlightedIndex("hidden group"))
        assertEquals(-1, preferences.findHighlightedIndex("disabled item"))
    }

    @Test
    fun `existing item match takes precedence over a group with the same title`() {
        val preferences = listOf(
            Preference.PreferenceGroup(
                title = "target",
                preferenceItems = persistentListOf(Preference.PreferenceItem.TextPreference("other")),
            ),
            Preference.PreferenceItem.TextPreference("target"),
        )

        assertEquals(3, preferences.findHighlightedIndex("target"))
    }
}
