package eu.kanade.tachiyomi.ui.reader.setting

// KMK -->
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonBorderCrop
import exh.util.MangaType
import exh.util.detectMangaType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ReaderModeChoiceTest {
    private fun automatic(vararg tags: String, description: String? = null, source: String? = null) =
        resolveReaderMode(ReadingMode.DEFAULT, ReadingMode.RIGHT_TO_LEFT, true) {
            detectMangaType(tags.toList(), description, source)
        }

    @Test
    fun `strip metadata wins over generic manga tags regardless of order`() {
        for (label in listOf("Манхва", "Манхуа", "Маньхуа", "Вебтун", "Веб-тун", "Manhwa", "WEBTOON", "Long Strip", "long_strip", "long-strip", "만화")) {
            val expected = ReaderModeChoice(ReadingMode.WEBTOON, automatic = true)
            assertEquals(expected, automatic("Манга", label), label)
            assertEquals(expected, automatic(label, "Manga"), label)
        }
        assertTrue(automatic(description = "Описание\nТип: МАНХВА\nСтатус: выходит").automatic)
        assertTrue(automatic(description = "Format: Long Strip").automatic)
        assertTrue(automatic(source = "Webtoons").automatic)
        assertTrue(automatic(source = "Manhwa Club").automatic)
    }

    @Test
    fun `multiple fields and translated strip labels beat generic metadata`() {
        for (label in listOf("Веб‑тун", "Веб_тун", "Веб  тун", "웹툰", "Long\u00a0Strip", "long — strip", "Длинная полоса", "Длинная лента")) {
            assertTrue(automatic("Манга", label).automatic, label)
            assertTrue(automatic(description = "Тип тайтла: Манга\r\nФормат чтения： $label").automatic, label)
        }
        assertTrue(automatic(description = "Type: Comic\nFormat: Long Strip").automatic)
        assertTrue(automatic(description = "Тип тайтла — Манхва (Корея)").automatic)
        assertTrue(automatic(description = "Тип: Манга | Формат: Вертикальная прокрутка").automatic)
        assertTrue(automatic(description = "Type: Korean Manhwa").automatic)
        assertTrue(automatic(description = "Тип произведения: Китайская маньхуа").automatic)
        assertTrue(automatic("Манхва", description = "Тип: Манга").automatic)
        assertFalse(automatic(description = "Тип: Манга", source = "Webtoons").automatic)
        assertFalse(automatic(description = "x".repeat(1024) + "\nТип: Манхва").automatic)
    }

    @Test
    fun `negative labels and incidental mentions do not select a strip`() {
        for (value in listOf("не манхва", "not a webtoon", "non-manhua", "без вебтунов")) {
            assertFalse(automatic(value).automatic, value)
            assertFalse(automatic(description = "Тип: $value").automatic, value)
        }
        assertFalse(automatic(description = "Тип тайтла: не манхва", source = "Webtoons").automatic)
        assertFalse(automatic(description = "Тип: Манга, происшествие на фестивале Webtoon").automatic)
        assertFalse(automatic("Korean", "корейский язык", "Full Color").automatic)
        for (source in listOf("NotWebtoon", "NotManhua", "Non-webtoon")) {
            assertFalse(automatic(source = source).automatic, source)
        }
        for (source in listOf("WebtoonXYZ", "Webtoons (NO)", "ManhwaTop", "ReadManhua", "Toonily", "Manhwa Club", "MangaToon", "WebComics")) {
            assertTrue(automatic(source = source).automatic, source)
        }
    }

    @Test
    fun `explicit modes and disabled detection never inspect the source`() {
        for (mode in ReadingMode.entries.filterNot { it == ReadingMode.DEFAULT }) {
            assertEquals(ReaderModeChoice(mode), resolveReaderMode(mode, ReadingMode.LEFT_TO_RIGHT, true) { error("manual") })
        }
        assertEquals(
            ReaderModeChoice(ReadingMode.VERTICAL),
            resolveReaderMode(ReadingMode.DEFAULT, ReadingMode.VERTICAL, false) { error("disabled") },
        )
    }

    @Test
    fun `ordinary pages and incidental words in a synopsis keep the preferred pager`() {
        val expected = ReaderModeChoice(ReadingMode.RIGHT_TO_LEFT)
        assertEquals(expected, automatic("Манга", source = "Webtoons"))
        assertEquals(expected, automatic("ужасы", description = "Новая манхва о путешественнике"))
        assertEquals(expected, automatic("notmanhwa", source = "Mixed catalog"))
        assertEquals(expected, automatic())
    }

    @Test
    fun `only solid opaque margins permit independent cropping`() {
        val white = IntArray(1024) { -1 }
        val black = IntArray(1024) { 0xff020304.toInt() }
        assertTrue(WebtoonBorderCrop.isMargin(white))
        assertTrue(WebtoonBorderCrop.isMargin(black))
        white[1023] = 0xff030303.toInt()
        black[0] = 0xff006600.toInt()
        assertFalse(WebtoonBorderCrop.isMargin(white))
        assertFalse(WebtoonBorderCrop.isMargin(black))
        assertFalse(WebtoonBorderCrop.isMargin(intArrayOf(0x00ffffff)))
    }
}
// KMK <--
