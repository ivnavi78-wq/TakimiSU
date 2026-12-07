package tachiyomi.domain.chapter.service

import java.math.BigDecimal
import java.text.Normalizer
import java.util.Locale

/** Discovery only: never proof for read flags, bookmarks or automatic bridge switches. */
object ChapterNumberingHints {
    data class Item(val id: Long, val key: ChapterIdentity.Key, val subtitle: String?)
    data class Hint(val targetIds: Set<Long>, val offset: BigDecimal, val anchors: Int)

    private fun normalize(value: String?): String? {
        val text = Normalizer.normalize(value.orEmpty(), Normalizer.Form.NFKC)
            .lowercase(Locale.ROOT).replace(Regex("""[^\p{L}\p{N}]+"""), " ").trim()
        return text.takeIf {
            it.count(Char::isLetter) >= 8 &&
                it !in setOf("chapter", "untitled", "без названия", "глава без названия") &&
                !Regex("""^(?:chapter|глава|season|сезон|volume|том|part|часть)\s*\d.*""").matches(it)
        }
    }

    fun infer(target: Item, scoped: List<Item>, continuous: List<Item>): Hint? {
        val key = target.key
        val number = key.number ?: return null
        if (key.kind != ChapterIdentity.Kind.WHOLE || (key.season == null && key.volume == null)) return null
        val local = scoped.filter {
            it.key.season == key.season && it.key.volume == key.volume &&
                it.key.kind == ChapterIdentity.Kind.WHOLE && it.key.number != null
        }
        val remote = continuous.filter {
            it.key.season == null && it.key.volume == null &&
                it.key.kind == ChapterIdentity.Kind.WHOLE && it.key.number != null
        }
        if (local.none { it.id == target.id && it.key == key }) return null
        // Only distinct subtitles unique in each supplied chapter list can anchor an offset.
        fun uniqueTitles(items: List<Item>) = items.mapNotNull { item ->
            normalize(item.subtitle)?.let { it to item }
        }.groupBy({ it.first }, { it.second }).mapNotNull { (title, entries) ->
            entries.singleOrNull()?.let { title to it }
        }.toMap()
        val localTitles = uniqueTitles(local)
        val remoteTitles = uniqueTitles(remote)
        val anchors = localTitles.mapNotNull { (title, item) ->
            remoteTitles[title]?.let { item to it }
        }
        if (anchors.size < 3) return null
        val offsets = anchors.map { (a, b) ->
            checkNotNull(b.key.number).subtract(checkNotNull(a.key.number)).stripTrailingZeros()
        }.distinct()
        val offset = offsets.singleOrNull() ?: return null
        if (offset.signum() == 0) return null
        val anchorNumbers = anchors.mapNotNull { it.first.key.number }.distinct()
        if (anchorNumbers.size < 3 || anchorNumbers.none { it < number } || anchorNumbers.none { it > number }) return null
        val predicted = number.add(offset)
        val candidates = remote.filter { it.key.number?.compareTo(predicted) == 0 }
        if (candidates.size != 1) return null
        val result = candidates.single()
        val localTitle = normalize(target.subtitle)
        val remoteTitle = normalize(result.subtitle)
        if (localTitle != null && remoteTitle != null && localTitle != remoteTitle) return null
        return Hint(setOf(result.id), offset, anchorNumbers.size)
    }
}
