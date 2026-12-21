package eu.kanade.tachiyomi.data.backup.create

/** Only prune older owned candidates after enough newer copies have been decoded. */
internal object BackupRetentionPolicy {
    // KMK --> The same document can be exposed as a plain URI and a tree URI.
    data class Document(val id: String, val name: String, val modified: Long, val bytes: Long)

    /** Only an unambiguous, published and unchanged directory can authorize a deletion. */
    fun candidates(files: Collection<Document>, current: String): List<Document> {
        if (files.count { it.id == current } != 1) return emptyList()
        if (files.distinctBy { it.name }.size != files.size || files.distinctBy { it.id }.size != files.size) return emptyList()
        val published = files.single { it.id == current }
        if (published.bytes <= 0 || published.modified <= 0) return emptyList()
        return files.filter { it.id != current && it.modified in 1L..published.modified && it.bytes >= 0 }
            .sortedWith(compareByDescending<Document> { it.modified }.thenByDescending { it.name })
    }

    fun <T> verifiedRemovals(
        current: String,
        keepExisting: Int,
        inventory: () -> Map<Document, T>,
        checkCancelled: () -> Unit,
        isValid: (T) -> Boolean,
    ): List<T> {
        checkCancelled()
        val before = inventory()
        val planned = removable(candidates(before.keys, current), keepExisting, checkCancelled) {
            isValid(before.getValue(it))
        }
        if (planned.isEmpty()) return emptyList()
        checkCancelled()
        val after = inventory()
        if (before.keys != after.keys) return emptyList()
        return planned.map(after::getValue)
    }
    // KMK <--

    fun <T> removable(
        newestFirst: List<T>,
        keepExisting: Int,
        checkCancelled: () -> Unit = {},
        maxInspections: Int = 12,
        isValid: (T) -> Boolean,
    ): List<T> {
        require(keepExisting >= 0 && maxInspections >= keepExisting)
        checkCancelled()
        if (newestFirst.size <= keepExisting) return emptyList()
        if (keepExisting == 0) return newestFirst
        var verified = 0
        for ((index, candidate) in newestFirst.asSequence().take(maxInspections).withIndex()) {
            checkCancelled()
            if (isValid(candidate)) verified++
            checkCancelled()
            if (verified == keepExisting) return newestFirst.drop(index + 1)
        }
        // Not enough readable copies: retain everything rather than guessing.
        return emptyList()
    }
}
