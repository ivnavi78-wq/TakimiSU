package eu.kanade.presentation.more.settings.screen

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettingsSearchRankingTest {
    @Test
    fun `exact and direct titles rank before descriptions`() {
        assertEquals(0, settingsSearchRank("  РАДАР  ", "Радар", ""))
        assertEquals(1, settingsSearchRank("Радар", "Радар и источники", ""))
        assertEquals(2, settingsSearchRank("Радар", "Настройки Радара", ""))
        assertEquals(3, settingsSearchRank("Радар", "Библиотека", "Бейдж опережения Радара"))
    }

    @Test
    fun `blank and unrelated queries do not match every setting`() {
        assertNull(settingsSearchRank("   ", "Радар", "Источники"))
        assertNull(settingsSearchRank("автоскролл", "Бэкап", "Экспорт конфигурации"))
    }

    @Test
    fun `search accepts Russian spelling and common hyphen variants`() {
        assertEquals(0, settingsSearchRank("черный список", "Чёрный список", ""))
        assertEquals(1, settingsSearchRank("автозаморозка", "Авто-заморозка онгоингов", ""))
        assertEquals(2, settingsSearchRank("Wi Fi", "Докачивать только по Wi-Fi", ""))
        assertNull(settingsSearchRank(" — ", "Радар", ""))
        // KMK -->
        assertEquals(0, settingsSearchRank("старые\u00a0записи\u202fзаморозки", "Старые записи заморозки", ""))
        // KMK <--
    }

    @Test
    fun `unordered terms can match a title and its group without outranking direct matches`() {
        assertEquals(2, settingsSearchRank("громкости скорость", "Скорость кнопками громкости", ""))
        assertEquals(4, settingsSearchRank("радар лимит", "Лимит источников", "Радар и источники"))
        assertNull(settingsSearchRank("радар звук", "Лимит источников", "Радар и источники"))
    }

    @Test
    fun `indexed Takimi titles identify distinct preference destinations`() {
        val settings = TakimiSetting.entries
        assertEquals(settings.size, settings.map { it.title }.distinct().size)
        assertEquals(TakimiSettingsGroup.LIBRARY_BADGES, TakimiSetting.BADGE_PIN.group)
        assertEquals(TakimiSettingsGroup.READER_ENGINE, TakimiSetting.READER_CRUISE.group)
        assertEquals(0, settingsSearchRank("значок закреплённого тайтла", TakimiSetting.BADGE_PIN.title, ""))
    }

    // KMK -->
    @Test
    fun `every static label and alias is searchable with its own group`() {
        for (entry in TakimiSetting.entries) {
            assertEquals(0, settingsSearchRank(entry.title, entry.title, entry.aliases))
            assertEquals(3, settingsSearchRank(entry.group, entry.title, entry.group + " " + entry.aliases), entry.name)
            if (entry.aliases.isNotBlank()) {
                val rank = settingsSearchRank(entry.aliases, entry.title, entry.aliases)
                assertEquals(true, rank != null && rank <= 3, entry.name)
            }
        }
    }

    @Test
    fun `optional diagnostics cards never redirect a jump into a manual check`() {
        for (comparison in listOf(false, true)) {
            for (history in listOf(false, true)) {
                val checks = 13
                val cards = buildList {
                    add("consent")
                    add("EXPORT")
                    if (comparison) add("comparison")
                    add("UPDATE")
                    add("METRICS")
                    if (history) add("history")
                    add("PROBES")
                    add("CHECKS")
                    repeat(checks) { add("manual") }
                    add("CLEAR")
                }
                for (section in DiagnosticSection.entries) {
                    assertEquals(section.name, cards[section.slot(comparison, history, checks)])
                }
            }
        }
    }
    // KMK <--
}
