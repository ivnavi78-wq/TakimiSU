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
}
