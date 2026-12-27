package eu.kanade.tachiyomi.data.backup.create

/** Only prune older owned candidates after enough newer copies have been decoded. */
internal object BackupRetentionPolicy {
    // KMK --> The same document can be exposed as a plain URI and a tree URI.
    data class Identity(
        val device: Long,
        val inode: Long,
        val bytes: Long,
        val modifiedSeconds: Long,
        val modifiedNanos: Long,
        val changedSeconds: Long,
        val changedNanos: Long,
    )

    data class Document(
        val id: String,
        val name: String,
        val modified: Long,
        val bytes: Long,
        val identity: Identity? = null,
    )

    /** Only an unambiguous, published and unchanged directory can authorize a deletion. */
    fun candidates(files: Collection<Document>, current: String): List<Document> {
        if (files.count { it.id == current } != 1) return emptyList()
        if (files.distinctBy { it.name }.size != files.size || files.distinctBy { it.id }.size != files.size) return emptyList()
        val published = files.single { it.id == current }
        if (published.bytes <= 0 || published.modified <= 0) return emptyList()
        return files.filter { it.id != current && it.modified in 1L..published.modified && it.bytes >= 0 }
            .sortedWith(compareByDescending<Document> { it.modified }.thenByDescending { it.name })
    }

    fun <T> rotate(
        current: String,
        keepExisting: Int,
        inventory: () -> Map<Document, T>,
        checkCancelled: () -> Unit,
        isValid: (T) -> Boolean,
        remove: (Document, T) -> Boolean,
    ) {
        checkCancelled()
        val before = inventory()
        val files = candidates(before.keys, current)
        val planned = removable(files, keepExisting, checkCancelled) { isValid(before.getValue(it)) }
        if (planned.isEmpty()) return
        val expected = before.keys.toMutableSet()
        // Bound decoding even if a directory contains years of files. Leave unrecognised, broken
        // and differently scoped archives alone, including those older than the retained copies.
        for (document in planned.take(12)) {
            checkCancelled()
            if (!isValid(before.getValue(document))) continue
            checkCancelled()
            val fresh = inventory()
            if (fresh.keys != expected) return
            checkCancelled()
            if (!remove(document, fresh.getValue(document))) return
            expected.remove(document)
        }
    }

    fun <T> removeIfUnchanged(
        original: T,
        expected: Identity,
        checkCancelled: () -> Unit,
        identity: (T) -> Identity?,
        detach: (T) -> T?,
        delete: (T) -> Boolean,
    ): Boolean {
        checkCancelled()
        if (identity(original) != expected) return false
        checkCancelled()
        val isolated = detach(original) ?: return false
        if (isolated == original) return false
        checkCancelled()
        // Rename changes ctime. The file object, payload size and precise mtime must survive.
        val moved = identity(isolated) ?: return false
        if (moved != expected.copy(changedSeconds = moved.changedSeconds, changedNanos = moved.changedNanos)) return false
        return delete(isolated)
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
