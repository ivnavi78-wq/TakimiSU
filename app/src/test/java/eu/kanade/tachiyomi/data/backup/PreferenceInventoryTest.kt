package eu.kanade.tachiyomi.data.backup

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference

// KMK -->
class PreferenceInventoryTest {
    @Test
    fun everyDeclaredSettingHasAnExplicitTransferPolicy() {
        val fixture = checkNotNull(javaClass.getResourceAsStream("/backup/preference-inventory.txt"))
        val entries = fixture.bufferedReader().use { input ->
            input.readLines().filterNot { it.isBlank() || it.startsWith("#") }
        }
        check(entries.isNotEmpty())
        for (line in entries) {
            val (policy, wrapper, name) = line.split(' ')
            val key = when (wrapper) {
                "plain" -> name
                "appStateKey" -> Preference.appStateKey(name)
                "privateKey" -> Preference.privateKey(name)
                else -> error("Unknown wrapper $wrapper")
            }
            for (includePrivate in listOf(false, true)) {
                for (sync in listOf(false, true)) {
                    val expected = when (policy) {
                        "public" -> true
                        "local" -> false
                        "private" -> includePrivate
                        "manual" -> !sync
                        "manual-private" -> !sync && includePrivate
                        else -> error("Missing policy for $name")
                    }
                    assertEquals(
                        expected,
                        BackupPreferencePolicy.allowApp(key, includePrivate, forSync = sync),
                        "$name private=$includePrivate sync=$sync",
                    )
                }
            }
        }
    }
}
// KMK <--
