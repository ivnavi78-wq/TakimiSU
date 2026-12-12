package eu.kanade.tachiyomi.ui.reader

// KMK -->
internal sealed interface ReaderTimer {
    data object Off : ReaderTimer
    data object Expired : ReaderTimer
    data class Minutes(val deadlineMs: Long, val seconds: Int) : ReaderTimer {
        fun at(nowMs: Long): ReaderTimer {
            val remaining = deadlineMs - nowMs
            if (remaining <= 0L) return Expired
            return copy(seconds = ((remaining + 999L) / 1_000L).toInt())
        }
    }

    data class Chapters(val left: Int, val chapter: Long?) : ReaderTimer {
        fun entered(id: Long): ReaderTimer = when {
            id <= 0L || chapter == id -> this
            chapter == null -> copy(chapter = id)
            left == 1 -> Expired
            else -> Chapters(left - 1, id)
        }
    }
}

internal fun intervalMillis(seconds: Float): Long? {
    if (!seconds.isFinite() || seconds <= 0f || seconds > 9999f) return null
    return (seconds * 1000.0).toLong().coerceAtLeast(1L)
}

internal fun nextReaderSpeed(current: Float, slots: List<Float>): Float {
    val unique = slots.distinct()
    val nearest = unique.indices.minByOrNull { kotlin.math.abs(unique[it] - current) } ?: return current
    return unique[(nearest + 1) % unique.size]
}
// KMK <--
