package exh.util

import android.content.Context
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.sy.SYMR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

fun Manga.mangaType(context: Context): String {
    return context.stringResource(
        when (mangaType()) {
            MangaType.TYPE_WEBTOON -> SYMR.strings.entry_type_webtoon
            MangaType.TYPE_MANHWA -> SYMR.strings.entry_type_manhwa
            MangaType.TYPE_MANHUA -> SYMR.strings.entry_type_manhua
            MangaType.TYPE_COMIC -> SYMR.strings.entry_type_comic
            else -> SYMR.strings.entry_type_manga
        },
    ).lowercase(Locale.getDefault())
}

/**
 * The type of comic the manga is (ie. manga, manhwa, manhua)
 */
fun Manga.mangaType(sourceName: String? = Injekt.get<SourceManager>().get(source)?.name): MangaType {
    // KMK -->
    return detectMangaType(genre.orEmpty(), description, sourceName)
}

// Only read labelled metadata lines. A title or synopsis mentioning another manhwa is not a format.
private val typeField = Regex(
    """(?m)(?:^|[;|])\h*(?:(?:тип|формат)(?:\h+(?:произведения|тайтла|чтения))?|type|format)\h*[:：\p{Pd}]\h*([^\r\n;|]{1,80})""",
    RegexOption.IGNORE_CASE,
)
private val labelSpacing = Regex("""[\h_\p{Pd}]+""")
private val fieldSeparator = Regex("""[,/()\[\]]""")
private fun label(pattern: String) = Regex("""(?<![\p{L}\p{N}])(?:$pattern)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val stripTag = label("""web ?toons?|веб ?туны?|웹툰|long ?strip|длинные страницы|длинная (?:полоса|лента)|вертикальная (?:лента|прокрутка)""")
private val manhwaTag = label("""(?:korean )?(?:manhwa|manwha)|(?:корейская )?манхва|만화""")
private val manhuaTag = label("""(?:chinese )?manhua|(?:китайская )?мань?хуа""")
private val mangaTag = label("""manga|манга""")
private val comicTag = label("""comics?|комиксы?""")
private val negation = label("""не|нет|без|no|not|non""")

internal fun detectMangaType(tags: List<String>, description: String?, sourceName: String?): MangaType {
    var fallback: MangaType? = null
    fun explicit(raw: String, field: Boolean = false): MangaType? {
        val value = labelSpacing.replace(raw, " ").trim()
        val negative = negation.containsMatchIn(value)
        // A description field must start with the format, not just mention it somewhere in a sentence.
        fun matches(marker: Regex) = if (field && !negative) marker.matchesAt(value, 0) else marker.containsMatchIn(value)
        val strip = when {
            matches(stripTag) -> MangaType.TYPE_WEBTOON
            matches(manhwaTag) -> MangaType.TYPE_MANHWA
            matches(manhuaTag) -> MangaType.TYPE_MANHUA
            else -> null
        }
        if (strip != null && !negative) return strip
        if (strip != null || matches(mangaTag)) fallback = MangaType.TYPE_MANGA
        if (fallback == null && matches(comicTag)) fallback = MangaType.TYPE_COMIC
        return null
    }
    tags.firstNotNullOfOrNull { explicit(it) }?.let { return it }
    // A generic type may be followed by a more specific format. Both outrank the source.
    for (field in typeField.findAll(description.orEmpty().take(1024))) {
        for (value in fieldSeparator.splitToSequence(field.groupValues[1])) {
            explicit(value, field = true)?.let { return it }
        }
    }
    fallback?.let { return it }
    val name = labelSpacing.replace(sourceName ?: return MangaType.TYPE_MANGA, " ").trim()
    if (negation.matchesAt(name, 0)) return MangaType.TYPE_MANGA
    return when {
        isWebtoonSource(name) || stripTag.containsMatchIn(name) -> MangaType.TYPE_WEBTOON
        isComicSource(name) -> MangaType.TYPE_COMIC
        isManhuaSource(name) || manhuaTag.containsMatchIn(name) -> MangaType.TYPE_MANHUA
        isManhwaSource(name) || manhwaTag.containsMatchIn(name) -> MangaType.TYPE_MANHWA
        else -> MangaType.TYPE_MANGA
    }
}

private fun isManhwaSource(sourceName: String): Boolean {
    return sourceName.contains("hiperdex", true) ||
        sourceName.contains("hmanhwa", true) ||
        sourceName.contains("instamanhwa", true) ||
        sourceName.contains("manhwa18", true) ||
        sourceName.contains("manhwa68", true) ||
        sourceName.contains("manhwa365", true) ||
        sourceName.contains("manhwahentaime", true) ||
        sourceName.contains("manhwamanga", true) ||
        sourceName.contains("manhwatop", true) ||
        sourceName.contains("manhwa club", true) ||
        sourceName.contains("manytoon", true) ||
        sourceName.contains("readmanhwa", true) ||
        sourceName.contains("skymanga", true) ||
        sourceName.contains("toonily", true)
}

private fun isWebtoonSource(sourceName: String): Boolean {
    return sourceName.contains("mangatoon", true) ||
        sourceName.contains("manmanga", true) ||
        // sourceName.contains("tapas", true) ||
        sourceName.contains("toomics", true) ||
        sourceName.contains("webcomics", true) ||
        sourceName.contains("webtoonxyz", true)
}
// KMK <--

private fun isComicSource(sourceName: String): Boolean {
    return sourceName.contains("8muses", true) ||
        sourceName.contains("allporncomic", true) ||
        sourceName.contains("ciayo comics", true) ||
        sourceName.contains("comicextra", true) ||
        sourceName.contains("comicpunch", true) ||
        sourceName.contains("cyanide", true) ||
        sourceName.contains("dilbert", true) ||
        sourceName.contains("eggporncomics", true) ||
        sourceName.contains("existential comics", true) ||
        sourceName.contains("hiveworks comics", true) ||
        sourceName.contains("milftoon", true) ||
        sourceName.contains("myhentaicomics", true) ||
        sourceName.contains("myhentaigallery", true) ||
        sourceName.contains("gunnerkrigg", true) ||
        sourceName.contains("oglaf", true) ||
        sourceName.contains("patch friday", true) ||
        sourceName.contains("porncomix", true) ||
        sourceName.contains("questionable content", true) ||
        sourceName.contains("readcomiconline", true) ||
        sourceName.contains("read comics online", true) ||
        sourceName.contains("swords comic", true) ||
        sourceName.contains("teabeer comics", true) ||
        sourceName.contains("xkcd", true)
}

// KMK -->
private fun isManhuaSource(sourceName: String): Boolean {
    return sourceName.contains("1st kiss manhua", true) ||
        sourceName.contains("hero manhua", true) ||
        sourceName.contains("manhuabox", true) ||
        sourceName.contains("manhuaus", true) ||
        sourceName.contains("manhuas world", true) ||
        sourceName.contains("manhuas.net", true) ||
        sourceName.contains("readmanhua", true) ||
        sourceName.contains("wuxiaworld", true)
}
// KMK <--

enum class MangaType {
    TYPE_MANGA,
    TYPE_MANHWA,
    TYPE_MANHUA,
    TYPE_COMIC,
    TYPE_WEBTOON,
}
