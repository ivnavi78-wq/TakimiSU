package eu.kanade.tachiyomi.data.backup.create

/** Keep the existing WorkManager payload format, but fail closed on missing manual inputs. */
internal object BackupRequestPolicy {
    fun options(auto: Boolean, location: String?, encoded: BooleanArray?): BackupOptions {
        if (!auto) {
            require(!location.isNullOrBlank()) { "Missing manual backup destination" }
            require(encoded != null) { "Missing manual backup options" }
        }
        val options = encoded?.let { BackupOptions.fromBooleanArray(it) } ?: BackupOptions()
        require(options.canCreate()) { "No backup sections selected" }
        require(!auto || !options.privateSettings) { "Automatic private export is not supported" }
        return options
    }
}
