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
private val typeField = Regex("""(?m)^\h*(?:тип(?:\h+произведения)?|формат|type|format)\h*[:：]\h*([^\r\n]{1,80})""", RegexOption.IGNORE_CASE)
private val stripTag = Regex("""(?<![\p{L}\p{N}])(?:web[ _-]?toons?|веб[ -]?туны?|long[ _-]?strip|длинные страницы|вертикальная лента)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val manhwaTag = Regex("""(?<![\p{L}\p{N}])(?:manhwa|manwha|манхва|만화)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)
private val manhuaTag = Regex("""(?<![\p{L}\p{N}])(?:manhua|мань?хуа)(?![\p{L}\p{N}])""", RegexOption.IGNORE_CASE)

internal fun detectMangaType(tags: List<String>, description: String?, sourceName: String?): MangaType {
    fun explicit(tag: String): MangaType? = when {
        stripTag.containsMatchIn(tag) -> MangaType.TYPE_WEBTOON
        manhwaTag.containsMatchIn(tag) -> MangaType.TYPE_MANHWA
        manhuaTag.containsMatchIn(tag) -> MangaType.TYPE_MANHUA
        else -> null
    }
    tags.firstNotNullOfOrNull(::explicit)?.let { return it }
    if (!description.isNullOrBlank()) {
        typeField.find(description.take(1024))?.groupValues?.get(1)?.let { value ->
            explicit(value)?.let { return it }
        }
    }
    return when {
        tags.any { it.contains("manga", true) || it.contains("манга", true) } -> MangaType.TYPE_MANGA
        tags.any { it.contains("comic", true) || it.contains("комикс", true) } -> MangaType.TYPE_COMIC
        sourceName == null -> MangaType.TYPE_MANGA
        isWebtoonSource(sourceName) || stripTag.containsMatchIn(sourceName) -> MangaType.TYPE_WEBTOON
        isComicSource(sourceName) -> MangaType.TYPE_COMIC
        isManhuaSource(sourceName) || manhuaTag.containsMatchIn(sourceName) -> MangaType.TYPE_MANHUA
        isManhwaSource(sourceName) || manhwaTag.containsMatchIn(sourceName) -> MangaType.TYPE_MANHWA
        else -> MangaType.TYPE_MANGA
    }
}
// KMK <--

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
        sourceName.contains("manwha", true) ||
        sourceName.contains("readmanhwa", true) ||
        sourceName.contains("skymanga", true) ||
        sourceName.contains("toonily", true) ||
        sourceName.contains("webtoonxyz", true)
}

private fun isWebtoonSource(sourceName: String): Boolean {
    return sourceName.contains("mangatoon", true) ||
        sourceName.contains("manmanga", true) ||
        // sourceName.contains("tapas", true) ||
        sourceName.contains("toomics", true) ||
        sourceName.contains("webcomics", true) ||
        sourceName.contains("webtoons", true) ||
        sourceName.contains("webtoon", true)
}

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

private fun isManhuaSource(sourceName: String): Boolean {
    return sourceName.contains("1st kiss manhua", true) ||
        sourceName.contains("hero manhua", true) ||
        sourceName.contains("manhuabox", true) ||
        sourceName.contains("manhuaus", true) ||
        sourceName.contains("manhuas world", true) ||
        sourceName.contains("manhuas.net", true) ||
        sourceName.contains("readmanhua", true) ||
        sourceName.contains("wuxiaworld", true) ||
        sourceName.contains("manhua", true)
}

enum class MangaType {
    TYPE_MANGA,
    TYPE_MANHWA,
    TYPE_MANHUA,
    TYPE_COMIC,
    TYPE_WEBTOON,
}
