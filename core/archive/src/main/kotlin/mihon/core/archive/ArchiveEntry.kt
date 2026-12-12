package mihon.core.archive

class ArchiveEntry(
    val name: String,
    val isFile: Boolean,
    val isEncrypted: Boolean,
    // KMK --> Stable across independent cursors on the same archive, even for duplicate paths.
    internal val ordinal: Int = -1,
    // KMK <--
)
