package eu.kanade.presentation.more.settings

import eu.kanade.presentation.more.settings.screen.SettingsSearchTarget
import kotlinx.collections.immutable.persistentListOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsSectionNavigationTest {
    private fun row(title: String, enabled: Boolean = true) =
        Preference.PreferenceItem.TextPreference(title = title, enabled = enabled)

    private fun group(title: String, vararg rows: Preference.PreferenceItem.TextPreference, enabled: Boolean = true) =
        Preference.PreferenceGroup(title, enabled, persistentListOf(*rows))

    @Test
    fun `section destinations count actual lazy slots including hidden rows`() {
        val preferences = listOf(
            row("Standalone"),
            group("First", row("Visible"), row("Hidden", false)),
            group("Disabled", row("Ignored"), enabled = false),
            group("No visible rows", row("Hidden", false)),
            group("Last", row("Visible")),
        )
        assertEquals(listOf("First" to 1, "Last" to 8), preferences.sectionDestinations())
        assertEquals(9, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "Visible", "Last")))
    }

    @Test
    fun `search distinguishes identical labels in different sections`() {
        val preferences = listOf(
            group("Paged", row("Transitions")),
            group("Webtoon", row("Transitions")),
        )
        assertEquals(1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "Transitions", "Paged")))
        assertEquals(4, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "Transitions", "Webtoon")))
        assertEquals(-1, preferences.findHighlightedIndex(SettingsSearchTarget("screen", "Transitions", "Missing")))
    }
}
