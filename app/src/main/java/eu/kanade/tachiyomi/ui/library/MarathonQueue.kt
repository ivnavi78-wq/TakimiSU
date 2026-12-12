package eu.kanade.tachiyomi.ui.library

// KMK -->
/** Skip unavailable titles in queue order and wrap only after the last title. */
internal fun List<Long>.marathonAfter(current: Long): List<Long> {
    val index = indexOf(current)
    if (index < 0) return this
    return buildList(size - 1) {
        addAll(this@marathonAfter.subList(index + 1, this@marathonAfter.size))
        addAll(this@marathonAfter.subList(0, index))
    }
}

internal fun List<Long>.moveMarathonTitle(id: Long, step: Int): List<Long>? {
    val index = indexOf(id)
    val target = index + step
    if (index < 0 || (step != -1 && step != 1) || target !in indices) return null
    return toMutableList().apply {
        this[index] = this[target]
        this[target] = id
    }
}

internal fun List<Long>.migrateMarathonTitle(from: Long, to: Long, replace: Boolean): List<Long> = when {
    from !in this -> this
    replace -> map { if (it == from) to else it }.distinct()
    to in this -> this
    else -> this + to
}
// KMK <--
