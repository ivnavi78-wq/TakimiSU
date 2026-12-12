package eu.kanade.tachiyomi.r7a

import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Test
import tachiyomi.domain.storage.service.StorageManager
import tachiyomi.domain.storage.service.StoragePreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

// KMK -->
class StorageContractsTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val storage = Injekt.get<StoragePreferences>()
    private val manager = Injekt.get<StorageManager>()
    private val first = File(context.filesDir, "root-first")
    private val second = File(context.filesDir, "root-second")

    private fun children() = listOf(
        manager.getDownloadsDirectory(),
        manager.getLocalSourceDirectory(),
        manager.getAutomaticBackupsDirectory(),
    )

    private suspend fun awaitRoot(root: File?) = withTimeout(15000) {
        val expected = listOf("downloads", "local", "autobackup").map { name -> root?.let { File(it, name).path } }
        while (children().map { it?.uri?.path } != expected) delay(50)
    }

    @Test
    fun switchStorageRoots() = runBlocking {
        var selected = false
        val guarded = object : ContextWrapper(context) {
            override fun startActivity(intent: Intent) = error("Unexpected settings request: ${intent.action}")
        }
        StorageManager.allowAccessStorage(guarded, storage) { selected = true }
        check(selected)
        check(first.mkdirs())
        storage.selectDirectory(Uri.fromFile(first).toString())
        awaitRoot(first)
        File(first, "downloads/keep").writeText("first")

        // The selected location is not a directory until access is renewed.
        check(second.createNewFile())
        val uri = Uri.fromFile(second).toString()
        storage.selectDirectory(uri)
        awaitRoot(null)
        check(second.delete() && second.mkdirs())
        instrumentation.waitForIdleSync()
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        val key = storage.baseStorageDirectory().key()
        val writes = AtomicInteger()
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, changed ->
            if (changed == key) writes.incrementAndGet()
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        try {
            storage.selectDirectory(uri)
            awaitRoot(second)
            instrumentation.waitForIdleSync()
            check(writes.get() == 0 && storage.location().uri == uri)
            check(File(first, "downloads/keep").readText() == "first")
            File(second, "local/keep").writeText("second")
        } finally {
            prefs.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    @Test
    fun reopenStorageRoot() = runBlocking {
        val loaded = storage.location()
        check(loaded == StoragePreferences.Location(Uri.fromFile(second).toString(), 0)) {
            val root = when (loaded.uri) {
                Uri.fromFile(first).toString() -> "first"
                Uri.fromFile(second).toString() -> "second"
                storage.baseStorageDirectory().defaultValue() -> "default"
                else -> "other"
            }
            "Unexpected restored root=$root set=${storage.baseStorageDirectory().isSet()} revision=${loaded.accessRevision}"
        }
        awaitRoot(second)
        check(File(second, "local/keep").readText() == "second")
        storage.selectDirectory(Uri.fromFile(first).toString())
        awaitRoot(first)
        check(File(first, "downloads/keep").readText() == "first")
        check(File(second, "local/keep").readText() == "second")
    }
}
// KMK <--
