package eu.kanade.tachiyomi.r7a

import android.content.SharedPreferences
import android.net.Uri
import androidx.preference.PreferenceManager
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.BackupNotifier
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.BooleanPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestorer
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncService
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.preferenceKey
import eu.kanade.tachiyomi.source.sourcePreferences
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

// KMK -->
/** A disposable, signed extension writes its own account data. No network, login, or real user data. */
class ExtensionPrivacyTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = PreferenceManager.getDefaultSharedPreferences(context)
    private val visible = setOf("language", "layout")
    private val privateKeys = setOf("server.hostname", "TokenStore", "bundle", "profile", "headers")
    private val localKeys = setOf("auto_upload_logs", "sync_privateSettings")

    @Test
    fun extensionPreferencesRoundTrip() = runBlocking<Unit> {
        val pkg = "dev.takimisu.fixture.r7a"
        val apk = File.createTempFile("extension-privacy", ".apk", context.cacheDir)
        val original = app.all.filterKeys { it in localKeys }
        try {
            instrumentation.context.assets.open("r7a/generated/ext-1.6.apk").use { input ->
                apk.outputStream().use { input.copyTo(it) }
            }
            check(ExtensionLoader.installPrivateExtensionFile(context, apk))
            val loaded = ExtensionLoader.loadExtensionFromPkgName(context, pkg)
            check(loaded is LoadResult.Success)
            val source = loaded.extension.sources.single() as ConfigurableSource
            val prefs = source.sourcePreferences()
            val manager = object : SourceManager by Injekt.get<SourceManager>() {
                override fun getAll(): List<Source> = listOf(source)
            }
            val creator = BackupCreator(context, false, preferenceBackupCreator = PreferenceBackupCreator(manager))
            for (includePrivate in listOf(false, true)) {
                check(prefs.edit().clear().commit())
                source.javaClass.getMethod("populateFixture", SharedPreferences::class.java).invoke(source, prefs)
                check(prefs.all.keys == visible + privateKeys + localKeys)
                check(app.edit().putBoolean("auto_upload_logs", true).putBoolean("sync_privateSettings", includePrivate).commit())
                val options = BackupOptions(privateSettings = includePrivate)
                check(creator.backupAppPreferences(options).none { it.key in localKeys })
                check(creator.backupAppPreferences(options, forSync = true).none { it.key in localKeys })
                verifyTransfers(creator, source, prefs, includePrivate)
            }
        } finally {
            apk.delete()
            val reset = app.edit()
            for (key in localKeys) {
                if (key in original) reset.putBoolean(key, original[key] as Boolean) else reset.remove(key)
            }
            ExtensionLoader.uninstallPrivateExtension(context, pkg)
            check(reset.commit())
        }
    }

    private suspend fun verifyTransfers(
        creator: BackupCreator,
        source: ConfigurableSource,
        prefs: SharedPreferences,
        includePrivate: Boolean,
    ) {
        val name = source.preferenceKey()
        val options = BackupOptions(
            libraryEntries = false,
            categories = false,
            appSettings = false,
            extensionStores = false,
            sourceSettings = true,
            savedSearchesFeeds = false,
            privateSettings = includePrivate,
        )
        val expectedKeys = if (includePrivate) visible + privateKeys else visible
        val expected = prefs.all.filterKeys { it in expectedKeys }
        val file = File.createTempFile("fixture", ".tachibk", context.cacheDir)
        val decoded = try {
            val uri = Uri.fromFile(file)
            creator.backup(uri, options)
            BackupDecoder(context).decode(uri)
        } finally {
            file.delete()
        }
        val group = decoded.backupSourcePreferences.single()
        check(group.sourceKey == name && group.prefs.map { it.key }.toSet() == expectedKeys)
        val outgoing = creator.backupSourcePreferences(options)
        check(outgoing.single().sourceKey == name && outgoing.single().prefs.toSet() == group.prefs.toSet())

        // Older writers could include local opt-ins. Restoring a file must not switch them on or off.
        val injected = localKeys.map { BackupPreference(it, BooleanPreferenceValue(!includePrivate)) }
        check(app.edit().putBoolean("auto_upload_logs", includePrivate).commit())
        check(prefs.edit().clear().putBoolean("auto_upload_logs", includePrivate).commit())
        val native = Backup(
            emptyList(),
            backupPreferences = injected,
            backupSourcePreferences = listOf(group.copy(prefs = group.prefs + injected)),
        )
        val selected = RestoreOptions(
            libraryEntries = false,
            categories = false,
            appSettings = true,
            extensionStores = false,
            sourceSettings = true,
            savedSearchesFeeds = false,
        )
        val restore = BackupRestorer(context, BackupNotifier(context), false)
        check(restore.restore(native, selected, notifyCompletion = false) == 0)
        check(prefs.all.filterKeys { it != "auto_upload_logs" } == expected)
        check(prefs.all["auto_upload_logs"] == includePrivate)
        check(localKeys.all { app.all[it] == includePrivate })

        val remoteKeys = listOf(
            BackupPreference("remote_visible", StringPreferenceValue("normal")),
            BackupPreference("remote_bundle", StringPreferenceValue("""{"login":{"refresh_token":"fixture-private"}}""")),
        )
        val remote = Backup(emptyList(), backupSourcePreferences = listOf(BackupSourcePreferences(name, remoteKeys + injected)))
        val service = object : SyncService(context, Json, Injekt.get<SyncPreferences>()) {
            override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup {
                validateOutgoingBackup(checkNotNull(syncData.backup))
                val merged = checkNotNull(mergeSyncData(syncData, SyncData(remote)).backup)
                validateOutgoingBackup(merged)
                beforeUpload()
                return merged
            }
        }
        val request = SyncData(Backup(emptyList(), backupSourcePreferences = outgoing))
        val merged = service.doSync(request)
        val acceptedKeys = if (includePrivate) expectedKeys + setOf("remote_visible", "remote_bundle") else expectedKeys + "remote_visible"
        check(merged.backupSourcePreferences.single().prefs.map { it.key }.toSet() == acceptedKeys)
        check(runCatching { service.doSync(SyncData(remote)) }.isFailure)
        if (!includePrivate) {
            val leaked = Backup(emptyList(), backupSourcePreferences = listOf(BackupSourcePreferences(name, remoteKeys)))
            check(runCatching { service.doSync(SyncData(leaked)) }.isFailure)
        }
        check(prefs.edit().clear().commit())
        val syncRestore = BackupRestorer(context, BackupNotifier(context), true)
        check(syncRestore.restore(merged, selected.copy(appSettings = false), notifyCompletion = false) == 0)
        check(prefs.all.keys == acceptedKeys)
        check(expected.all { (key, value) -> prefs.all[key] == value })
        check(localKeys.all { app.all[it] == includePrivate })
    }
}
// KMK <--
