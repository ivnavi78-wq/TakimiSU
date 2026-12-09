package eu.kanade.tachiyomi.data.backup.create

/** Only prune older owned candidates after enough newer copies have been decoded. */
internal object BackupRetentionPolicy {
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
