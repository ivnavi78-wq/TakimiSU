package eu.kanade.tachiyomi.ui.reader.model

sealed class ChapterTransition : ReaderItem {

    abstract val from: ReaderChapter
    abstract val to: ReaderChapter?

    class Prev(
        override val from: ReaderChapter,
        override val to: ReaderChapter?,
    ) : ChapterTransition()

    class Next(
        override val from: ReaderChapter,
        override val to: ReaderChapter?,
    ) : ChapterTransition()

    // KMK --> The same boundary may be seen as Next(A, B) or Prev(B, A).
    // At either end, null is meaningful and must stay on the correct side.
    private val before: ReaderChapter? get() = if (this is Next) from else to
    private val after: ReaderChapter? get() = if (this is Next) to else from
    internal val endsBook: Boolean get() = this is Next && to == null

    override fun equals(other: Any?): Boolean =
        this === other || (other is ChapterTransition && before == other.before && after == other.after)

    override fun hashCode(): Int = 31 * (before?.hashCode() ?: 0) + (after?.hashCode() ?: 0)
    // KMK <--

    override fun toString(): String {
        return "${javaClass.simpleName}(from=${from.chapter.url}, to=${to?.chapter?.url})"
    }
}
