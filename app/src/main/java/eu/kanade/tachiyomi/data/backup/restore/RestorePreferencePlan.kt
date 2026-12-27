package eu.kanade.tachiyomi.data.backup.restore

// KMK -->
/** Only primitive SharedPreferences values enter this plan. A null rollback value removes a newly added key. */
internal class RestorePreferencePlan(private val before: Map<String, *>) {
    private val expected = mutableMapOf<String, Any>()

    fun stage(key: String, value: Any): Boolean {
        if (key in expected) return false
        val old = before[key]
        if (value is Set<*>) {
            if (value.any { it !is String }) return false
            if (old != null && (old !is Set<*> || old.any { it !is String })) return false
        } else if (old != null && old.javaClass != value.javaClass) {
            return false
        }
        expected[key] = value
        return true
    }

    fun canCommit(current: Map<String, *>): Boolean = expected.keys.all { before[it] == current[it] }

    fun rollbackValues(current: Map<String, *>): Map<String, Any?> = buildMap {
        for ((key, value) in expected) {
            if (current[key] == value && before[key] != value) put(key, before[key])
        }
    }
}
// KMK <--
