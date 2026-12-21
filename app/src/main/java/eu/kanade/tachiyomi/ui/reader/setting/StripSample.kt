package eu.kanade.tachiyomi.ui.reader.setting

// KMK -->
internal enum class StripShape {
    ORDINARY,
    TALL,
    STRIP,
    ;

    companion object {
        fun from(width: Int, height: Int): StripShape = when {
            width < 320 || height < 960 -> ORDINARY
            height * 2L >= width * 7L -> STRIP
            height >= width * 2L -> TALL
            else -> ORDINARY
        }
    }
}

/** A bounded window around the opening page, including resumes near the end of a chapter. */
internal class StripSample(start: Int) {
    private val offset = (start.coerceAtLeast(0) - 1).coerceAtLeast(0)
    private val shapes = arrayOfNulls<StripShape>(4)

    fun needs(index: Int): Boolean = index - offset in shapes.indices && shapes[index - offset] == null

    fun record(index: Int, shape: StripShape) {
        if (needs(index)) shapes[index - offset] = shape
    }

    fun matches(index: Int): Boolean {
        val i = index - offset
        val current = shapes.getOrNull(i) ?: return false
        val next = shapes.getOrNull(i + 1)
        // A standard cover can precede a long strip. Two moderately tall pages must be neighbours.
        if (current == StripShape.STRIP || (index == 0 && next == StripShape.STRIP)) return true
        if (current != StripShape.TALL) return false
        val previous = shapes.getOrNull(i - 1)
        return previous == StripShape.TALL || previous == StripShape.STRIP ||
            next == StripShape.TALL || next == StripShape.STRIP
    }
}
// KMK <--
