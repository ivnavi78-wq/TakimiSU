package tachiyomi.source.local.metadata

import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import mihon.core.archive.EpubReader
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException

/**
 * Fills manga and chapter metadata using this epub file's metadata.
 */
fun EpubReader.fillMetadata(manga: SManga, chapter: SChapter) {
    val ref = getPackageHref()
    val doc = getPackageDocument(ref)

    val title = doc.getElementsByTag("dc:title").first()
    val publisher = doc.getElementsByTag("dc:publisher").first()
    val creator = doc.getElementsByTag("dc:creator").first()
    val description = doc.getElementsByTag("dc:description").first()
    creator?.text()?.let { manga.author = it }
    description?.text()?.let { manga.description = it }

    title?.text()?.let { chapter.name = it }

    if (publisher != null) {
        chapter.scanlator = publisher.text()
    } else if (creator != null) {
        chapter.scanlator = creator.text()
    }

    // KMK -->
    val dates = doc.getElementsByTag("dc:date").asSequence() +
        doc.select("meta[property=dcterms:modified]").asSequence()
    dates.mapNotNull { parseEpubDate(it.text()) }.firstOrNull()?.let { chapter.date_upload = it }
    // KMK <--
}

// KMK -->
private val compactOffset = Regex("([+-]\\d{2})(\\d{2})$")

internal fun parseEpubDate(value: String): Long? {
    val date = value.trim()
    return try {
        if (date.length == 10) {
            LocalDate.parse(date).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli()
        } else {
            OffsetDateTime.parse(date.replace(compactOffset, "$1:$2")).toInstant().toEpochMilli()
        }
    } catch (_: DateTimeParseException) {
        null
    } catch (_: ArithmeticException) {
        null
    }
}
// KMK <--
