package eu.kanade.presentation.more.settings

import eu.kanade.presentation.more.settings.screen.SettingsSearchTarget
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

        assertEquals(1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "first group", isHeader = true)))
        assertEquals(3, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "first item", "first group")))
        assertEquals(5, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "second group", isHeader = true)))
        assertEquals(6, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "second item", "second group")))
        assertEquals(-1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "hidden group", isHeader = true)))
        assertEquals(-1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "disabled item", "first group")))
    }

    @Test
    fun `a group and a standalone item sharing a title resolve independently`() {
        val preferences = listOf(
            Preference.PreferenceGroup(
                title = "target",
                preferenceItems = persistentListOf(Preference.PreferenceItem.TextPreference("other")),
            ),
            Preference.PreferenceItem.TextPreference("target"),
        )

        assertEquals(0, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "target", isHeader = true)))
        assertEquals(3, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "target")))
        assertEquals(-1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "other")))
    }
}
