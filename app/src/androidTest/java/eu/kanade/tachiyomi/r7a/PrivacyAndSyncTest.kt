package eu.kanade.tachiyomi.r7a

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import eu.kanade.domain.sync.DriveCredentialStore
import eu.kanade.domain.sync.DriveTokens
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.sync.SyncSecretStore
import eu.kanade.presentation.more.settings.screen.SettingsTakimiDiagnosticsScreen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.backup.BackupDecoder
import eu.kanade.tachiyomi.data.backup.create.BackupCreator
import eu.kanade.tachiyomi.data.backup.create.BackupOptions
import eu.kanade.tachiyomi.data.backup.create.creators.PreferenceBackupCreator
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringSetPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.restorers.PreferenceRestorer
import eu.kanade.tachiyomi.data.library.LibraryUpdateSummary
import eu.kanade.tachiyomi.data.library.PendingJobDiagnostics
import eu.kanade.tachiyomi.data.library.TakimiManualDiagnostics
import eu.kanade.tachiyomi.data.library.TakimiTimings
import eu.kanade.tachiyomi.data.sync.SyncDataJob
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.data.sync.SyncWorkPolicy
import eu.kanade.tachiyomi.data.sync.service.GoogleDriveService
import eu.kanade.tachiyomi.data.sync.service.SyncData
import eu.kanade.tachiyomi.data.sync.service.SyncService
import eu.kanade.tachiyomi.source.ConfigurableSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.preferenceKey
import eu.kanade.tachiyomi.source.sourcePreferences
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import eu.kanade.tachiyomi.ui.setting.track.GoogleDriveLoginActivity
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.delay
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.protobuf.ProtoBuf
import org.json.JSONObject
import org.junit.Test
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.TimeUnit

// KMK -->
/** Only simulated values in a dedicated clean emulator install. No service login or provider calls. */
class PrivacyAndSyncTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val sync = Injekt.get<SyncPreferences>()
    private val store = Injekt.get<PreferenceStore>()
    private val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val drive = DriveCredentialStore(context)
    private val work = context.workManager

    /** Publish once, then simulate Android reporting that the corresponding disk commit failed. */
    private class FailFirstCommit(val target: SharedPreferences) : SharedPreferences by target {
        private var first = true

        override fun edit(): SharedPreferences.Editor {
            val actual = target.edit()
            if (!first) return actual
            first = false
            return object : SharedPreferences.Editor by actual {
                override fun commit(): Boolean {
                    check(actual.commit())
                    return false
                }
            }
        }
    }

    private fun checkCredentialRollback() {
        val failedDrive = DriveCredentialStore(FailFirstCommit(preferences))
        check(runCatching { failedDrive.write(DriveTokens("access-one", "refresh-one")) }.isFailure)
        check(drive.read().access == "access-two" && drive.read().refresh == "refresh-two")
        check(runCatching { DriveCredentialStore(FailFirstCommit(preferences)).clear() }.isFailure)
        check(drive.read().refresh == "refresh-two")
        for (key in SyncSecretStore.portableKeys) {
            val current = SyncSecretStore(context).read(key)
            for (next in listOf("legacy-marker", "")) {
                val failed = SyncSecretStore(FailFirstCommit(preferences))
                check(runCatching { failed.write(key, next) }.isFailure)
                check(SyncSecretStore(context).read(key) == current && !preferences.contains(key))
            }
        }
    }

    private suspend fun verifyConnectionRestore() {
        val failedSync = SyncPreferences(store, secretStore = SyncSecretStore(FailFirstCommit(preferences)))
        val failed = PreferenceRestorer(context, syncPreferences = { failedSync })
        val revision = sync.requestRevision()
        val service = sync.syncService().get()
        val previousUrl = sync.webDavUrl().get()
        val incoming = listOf(
            BackupPreference("connection_webdav_url", StringPreferenceValue("https://restore.invalid")),
            BackupPreference(SyncSecretStore.DAV_PASSWORD, StringPreferenceValue("incoming")),
            BackupPreference("sync_service", IntPreferenceValue(1)),
        )
        check(failed.restoreApp(incoming, null) == 3)
        check(sync.webDavPassword().get() == "dav-fixture" && sync.webDavUrl().get() == previousUrl)
        check(sync.syncService().get() == service && sync.requestRevision() == revision)
        val restorer = PreferenceRestorer(context)
        check(restorer.restoreApp(incoming.take(2), null) == 0)
        check(sync.webDavPassword().get() == "incoming" && sync.webDavUrl().get() == "https://restore.invalid")
        check(!preferences.contains(SyncSecretStore.DAV_PASSWORD) && sync.requestRevision() != revision)
        check(restorer.restoreApp(incoming.take(1), null) == 0)
        check(sync.webDavPassword().get().isEmpty())
        sync.webDavUrl().set(previousUrl)
        sync.webDavPassword().set("dav-fixture")
        val local = context.getSharedPreferences("restore-filter-test", Context.MODE_PRIVATE)
        val filters = PreferenceRestorer(context, preferenceStore = AndroidPreferenceStore(context, local))
        val settings = listOf(
            BackupPreference("default_category", IntPreferenceValue(0)),
            BackupPreference("library_update_categories", StringSetPreferenceValue(setOf("0", "999999"))),
        )
        check(filters.restoreApp(settings, null) == 0)
        check(local.getInt("default_category", -1) == 0)
        check(local.getStringSet("library_update_categories", null) == setOf("0"))
        check(local.edit().clear().commit())
    }

    /** Use the same preference files, creator, decoder, merge and wire format as a configurable extension. */
    private suspend fun verifySourceConsent() {
        val source = object : ConfigurableSource, Source by StubSource(9652233820L, "ru", "Fixture") {
            override fun setupPreferenceScreen(screen: PreferenceScreen) = Unit
        }
        val manager = object : SourceManager by Injekt.get<SourceManager>() {
            override fun getAll(): List<Source> = listOf(source)
        }
        val creator = BackupCreator(context, false, preferenceBackupCreator = PreferenceBackupCreator(manager))
        val prefs = source.sourcePreferences()
        check(prefs.all.isEmpty())
        val publicKeys = setOf("ScanlatorUsername", "token_color", "DOMAIN_PREF_EX")
        val secrets = setOf(
            "exmanga_email", "exmanga_name", "exmanga_password", "exmanga_token",
            "USER_ID", "email", "password", "TokenStore", "access_token", "device_id", "APIKEY", "APIURL",
            "pref_custom_base_url_${source.id}", "server.username.4", Preference.privateKey("fixture"),
        )
        val toggle = "sync_privateSettings"
        val previous = preferences.all[toggle] as? Boolean
        val proto = Injekt.get<ProtoBuf>()
        try {
            val edit = prefs.edit()
            publicKeys.forEach { edit.putString(it, "public") }
            secrets.forEach { edit.putString(it, "legacy-marker") }
            edit.putBoolean("auto_upload_logs", true)
            check(edit.putString(Preference.appStateKey("never"), "legacy-marker").commit())
            for (includePrivate in listOf(false, true)) {
                check(preferences.edit().putBoolean(toggle, includePrivate).commit())
                val options = BackupOptions(libraryEntries = false, appSettings = false, sourceSettings = true, privateSettings = includePrivate)
                val expected = if (includePrivate) publicKeys + secrets else publicKeys
                fun verify(groups: List<BackupSourcePreferences>, keys: Set<String>) {
                    val group = groups.single()
                    check(group.sourceKey == source.preferenceKey())
                    check(group.prefs.map { it.key }.toSet() == keys && group.prefs.size == keys.size)
                    check(group.prefs.none { !includePrivate && it.value == StringPreferenceValue("legacy-marker") })
                }
                val file = File.createTempFile("source", ".tachibk", context.cacheDir)
                try {
                    val uri = Uri.fromFile(file)
                    creator.backup(uri, options)
                    verify(BackupDecoder(context).decode(uri).backupSourcePreferences, expected)
                } finally {
                    file.delete()
                }
                val outgoing = creator.backupSourcePreferences(options)
                verify(outgoing, expected)
                check(creator.backupSourcePreferences(options.copy(sourceSettings = false)).isEmpty())
                // A remote snapshot may have been written with a different consent setting.
                val remote = BackupSourcePreferences(
                    source.preferenceKey(),
                    listOf(
                        BackupPreference("imageResolution_ru", StringPreferenceValue("public")),
                        BackupPreference("account.email", StringPreferenceValue("legacy-marker")),
                    ),
                )
                val service = object : SyncService(context, Json, sync) {
                    override suspend fun doSync(syncData: SyncData, beforeUpload: suspend () -> Unit): Backup {
                        val other = SyncData(Backup(emptyList(), backupSourcePreferences = listOf(remote)))
                        val merged = checkNotNull(mergeSyncData(syncData, other).backup)
                        validateOutgoingBackup(merged)
                        beforeUpload()
                        return proto.decodeFromByteArray(Backup.serializer(), proto.encodeToByteArray(Backup.serializer(), merged))
                    }
                }
                val merged = service.doSync(SyncData(Backup(emptyList(), backupSourcePreferences = outgoing)))
                val incoming = if (includePrivate) setOf("imageResolution_ru", "account.email") else setOf("imageResolution_ru")
                verify(merged.backupSourcePreferences, expected + incoming)
            }
        } finally {
            val restore = preferences.edit()
            if (previous == null) restore.remove(toggle) else restore.putBoolean(toggle, previous)
            check(restore.commit() && prefs.edit().clear().commit())
        }
    }

    @Test
    fun consentAndPrivateBackup() = runBlocking {
        val failed = PreferenceRestorer(context, preferenceStore = AndroidPreferenceStore(context, FailFirstCommit(preferences)))
        val settings = listOf("first", "second").map { BackupPreference("restore-fixture-$it", StringPreferenceValue("value")) }
        check(failed.restoreApp(settings, null) == 2)
        check(failed.restoreApp(settings, null) == 0)
        check(settings.all { preferences.getString(it.key, null) == "value" })
        check(LibraryUpdateSummary.begin(store) == null)
        check(LibraryUpdateSummary.setEnabled(store, true))
        val consent = checkNotNull(LibraryUpdateSummary.begin(store))
        check(LibraryUpdateSummary.clear(store))
        check(LibraryUpdateSummary.begin(store) != consent)
        LibraryUpdateSummary.withConsent(store, consent) { error("Expired consent accepted") }
        val fresh = checkNotNull(LibraryUpdateSummary.begin(store))
        val summary = LibraryUpdateSummary(
            elapsedMillis = 411L, queued = 3, successful = 3, deferred = 0, skipped = 0, failed = 0, newTitles = 1,
            newChapters = 7, status = "completed", automatic = false, versionCode = 200, selectionScope = "all_library", attempted = 3,
        )
        val localIds = listOf(87491234042L)
        val previous = summary.copy(elapsedMillis = 412L)
        LibraryUpdateSummary.save(store, fresh, previous, localIds)
        val previousRaw = LibraryUpdateSummary.preference(store).get()
        LibraryUpdateSummary.save(store, fresh, summary, localIds)
        val encoded = LibraryUpdateSummary.preference(store).get()
        check(LibraryUpdateSummary.decode(encoded) == summary)
        val history = Preference.appStateKey("takimisu_update_history_v1")
        val archived = Preference.appStateKey("takimisu_timing_history_v1_removed")
        val obsolete = Preference.appStateKey("takimisu_timing_v1_library_update_manual")
        check(!preferences.contains(history))
        check(LibraryUpdateSummary.localSourceIds(fresh, previousRaw).isEmpty())
        val metric = TakimiTimings.Metric.STATISTICS
        TakimiTimings.record(store, fresh, metric, TakimiTimings.Sample(71, "returned", true))
        val current = checkNotNull(TakimiManualDiagnostics.update(store, fresh) { it.copy(observations = mapOf("BACKUP" to "pass")) })
        val timingKey = Preference.appStateKey("takimisu_timing_v1_statistics")
        val timingRaw = checkNotNull(preferences.getString(timingKey, null))
        val manualRaw = checkNotNull(preferences.getString(TakimiManualDiagnostics.key, null))
        check(
            preferences.edit()
                .putString(history, "[$previousRaw]")
                .putString(archived, "[$timingRaw]")
                .putString(obsolete, timingRaw)
                .commit(),
        )
        // The standalone portable JSON must also exclude local state, even before migration.
        val portable = TakimiBackupManager.exportPortableJson(store)
        val localKeys = listOf(history, archived, obsolete, timingKey, TakimiManualDiagnostics.key, LibraryUpdateSummary.preference(store).key())
        check(localKeys.none { it in portable } && fresh !in portable && localIds.single().toString() !in portable)
        check(LibraryUpdateSummary.pruneObsolete(store))
        check(listOf(history, archived, obsolete).none(preferences::contains))
        check(LibraryUpdateSummary.preference(store).get() == encoded)
        check(TakimiManualDiagnostics.read(store, fresh) == current)
        val snapshot = checkNotNull(TakimiTimings.exportSnapshot(store, fresh))
        val payload = SettingsTakimiDiagnosticsScreen.report(snapshot, current, JSONObject(), null)
        val json = JSONObject(payload)
        check(json.getInt("schema") == 6 && json.getJSONObject("library_update").getLong("elapsed_ms") == summary.elapsedMillis)
        check(!json.has("historical_library_updates") && !json.has("historical_timings"))
        check(localIds.single().toString() !in payload && fresh !in payload)
        val timings = json.getJSONArray("automatic_timings")
        val rows = (0 until timings.length()).map { timings.getJSONObject(it) }
        check(rows.all { it.getInt("version_code") == BuildConfig.VERSION_CODE && !it.getString("metric").startsWith("LIBRARY_UPDATE_") })
        check(rows.any { it.getString("metric") == metric.name })
        check(LibraryUpdateSummary.localSourceIds(fresh, encoded) == localIds)
        check(localIds.single().toString() !in encoded)
        store.getBoolean("analytics", false).set(true)
        store.getString("connection_google_drive_access_token", "").set("legacy-marker")
        store.getString("reader_fixture", "").set("portable")
        store.getString("discord_accounts", "").set("""[{"id":"42","username":"fixture","token":"fixture-discord"}]""")
        // A failed migration must keep its only readable legacy value and remove the unpublished pair.
        val apiKey = SyncSecretStore.API_KEY
        check(preferences.edit().putString(apiKey, "api-fixture").commit())
        check(runCatching { SyncSecretStore(FailFirstCommit(preferences)).migrate(apiKey) }.isFailure)
        check(!preferences.contains(SyncSecretStore.protectedKey(apiKey)))
        check(preferences.getString(apiKey, null) == "api-fixture")
        SyncSecretStore(context).migrate(apiKey)
        sync.webDavPassword().set("dav-fixture")
        drive.write(DriveTokens("access-one", "refresh-one"))
        drive.write(DriveTokens("access-two", "refresh-two"))
        check(drive.read().access == "access-two")
        checkCredentialRollback()
        verifyConnectionRestore()
        for (key in SyncSecretStore.portableKeys) {
            check(!preferences.contains(key) && preferences.contains(SyncSecretStore.protectedKey(key)))
        }
        check(preferences.contains(DriveCredentialStore.PAIR))
        val creator = BackupCreator(context, false)
        for (includePrivate in listOf(false, true)) {
            val options = BackupOptions(libraryEntries = false, privateSettings = includePrivate)
            val file = File.createTempFile("private", ".tachibk", context.cacheDir)
            try {
                val uri = Uri.fromFile(file)
                creator.backup(uri, options)
                val manual = BackupDecoder(context).decode(uri).backupPreferences
                val exchange = creator.backupAppPreferences(options, forSync = true)
                for (group in listOf(manual, exchange)) {
                    check(group.none { Preference.isAppState(it.key) || it.key == "analytics" || it.key.startsWith("connection_google_drive_") })
                    check(group.any { it.key == "reader_fixture" })
                    check(group.none { (it.value as? StringPreferenceValue)?.value in setOf(fresh, encoded, previousRaw, timingRaw, manualRaw, "refresh-two", "legacy-marker") })
                }
                check(exchange.none { it.key in SyncSecretStore.portableKeys || it.key == "discord_accounts" })
                check(manual.any { it.key == "discord_accounts" } == includePrivate)
                val secrets = manual.filter { it.key in SyncSecretStore.portableKeys }
                check(secrets.size == if (includePrivate) 2 else 0)
                if (includePrivate) {
                    check(secrets.map { (it.value as StringPreferenceValue).value }.toSet() == setOf("api-fixture", "dav-fixture"))
                }
            } finally {
                file.delete()
            }
        }
        verifySourceConsent()
        check(LibraryUpdateSummary.setEnabled(store, false))
        LibraryUpdateSummary.save(store, fresh, summary, localIds)
        check(LibraryUpdateSummary.preference(store).get().isEmpty())
        check(listOf(history, archived, obsolete, timingKey, TakimiManualDiagnostics.key).none(preferences::contains))
        check(TakimiTimings.exportSnapshot(store, fresh) == null)
        check(LibraryUpdateSummary.localSourceIds(fresh, encoded).isEmpty())
        check(LibraryUpdateSummary.begin(store) == null)
        // Simulate an older install with no consent and orphaned, unreadable records on disk.
        // CI stops the process before rotationAndQueuedSync. Only startup should remove these.
        check(preferences.edit().putString(history, "obsolete").putString(archived, "obsolete").commit())
    }

    @Test
    fun rotationAndQueuedSync() = runBlocking {
        withTimeout(10_000) {
            while (preferences.contains(Preference.appStateKey("takimisu_update_history_v1"))) delay(50)
        }
        check(LibraryUpdateSummary.begin(store) == null)
        check(LibraryUpdateSummary.preference(store).get().isEmpty())
        check(!preferences.contains(Preference.appStateKey("takimisu_update_history_v1")))
        check(!preferences.contains(TakimiManualDiagnostics.key))
        check(preferences.all.keys.none { TakimiTimings.isTimingKey(it) })
        check(drive.read().refresh == "refresh-two" && sync.webDavPassword().get() == "dav-fixture")
        check(preferences.edit().putString(DriveCredentialStore.PAIR, "invalid-fixture").commit())
        val failure = runCatching { drive.read() }.exceptionOrNull()
        check(failure is IllegalStateException && "invalid-fixture" !in failure.message.orEmpty())
        sync.clearGoogleDriveTokens()
        check(!preferences.contains(DriveCredentialStore.PAIR))
        drive.write(DriveTokens("new-access", "new-refresh"))
        check(drive.read().refresh == "new-refresh")
        sync.syncService().set(SyncManager.SyncService.GOOGLE_DRIVE.value)
        sync.syncInterval().set(1440)
        val callback = Uri.parse("${GoogleDriveService.REDIRECT_URI}?state=fixture")
        val route = Intent(Intent.ACTION_VIEW, callback).addCategory(Intent.CATEGORY_BROWSABLE).setPackage(context.packageName)
        check(route.resolveActivity(context.packageManager)?.className == GoogleDriveLoginActivity::class.java.name)
        check(GoogleDriveService.stateFromCallback(callback) == "fixture")
        for (invalid in listOf(
            "${GoogleDriveService.REDIRECT_URI}?state=a&state=b",
            "${GoogleDriveService.REDIRECT_URI}?state=fixture#extra",
            "eu.kanade.google.oauth://other/oauth2redirect?state=fixture",
            "eu.kanade.google.oauth:/other?state=fixture",
            "eu.kanade.google.oauth:opaque?state=fixture",
        )) {
            check(GoogleDriveService.stateFromCallback(Uri.parse(invalid)) == null)
        }
        val hasAsset = runCatching { context.assets.open("client_secrets.json").use { true } }.getOrDefault(false)
        check(sync.driveConfigured == hasAsset)
        if (!hasAsset) {
            // A pre-upgrade request with a current revision and stored credentials must not block chapters.
            check(!sync.isSyncEnabled())
            val timestamp = sync.lastSyncTimestamp().get()
            SyncDataJob.setupTask(context)
            check(active(SyncWorkPolicy.TAG_AUTO).isEmpty())
            val queued = OneTimeWorkRequestBuilder<SyncDataJob>()
                .addTag(SyncWorkPolicy.TAG_JOB).addTag(SyncWorkPolicy.TAG_MANUAL)
                .addTag(SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE).setInputData(SyncDataJob.selectionData(sync)).build()
            work.enqueue(queued).result.await()
            withTimeout(20000) {
                while (work.getWorkInfoById(queued.id).await()?.state?.isFinished != true) delay(100)
            }
            check(work.getWorkInfoById(queued.id).await()?.state == WorkInfo.State.SUCCEEDED)
            check(sync.lastSyncTimestamp().get() == timestamp)
            check(sync.syncService().get() == SyncManager.SyncService.GOOGLE_DRIVE.value)
            check(sync.syncInterval().get() == 1440 && drive.read().refresh == "new-refresh")
        }
        sync.clearGoogleDriveTokens()
        check(!sync.isSyncEnabled())
        sync.clientAPIKey().delete()
        sync.webDavPassword().delete()
        check(SyncSecretStore.portableKeys.none { preferences.contains(SyncSecretStore.protectedKey(it)) })

        sync.syncService().set(SyncManager.SyncService.WEB_DAV.value)
        sync.syncInterval().set(1440)
        SyncDataJob.setupTask(context)
        val old = SyncDataJob.selectionData(sync)
        sync.webDavFolder().set("changed")
        sync.webDavFolder().set("komikku")
        check(old != SyncDataJob.selectionData(sync))
        val stale = OneTimeWorkRequestBuilder<SyncDataJob>()
            .addTag(SyncWorkPolicy.TAG_JOB).addTag(SyncWorkPolicy.TAG_MANUAL)
            .addTag(SyncWorkPolicy.TAG_BEFORE_LIBRARY_UPDATE).setInputData(old).build()
        work.enqueue(stale).result.await()
        withTimeout(20000) {
            while (work.getWorkInfoById(stale.id).await()?.state?.isFinished != true) delay(100)
        }
        check(work.getWorkInfoById(stale.id).await()?.state == WorkInfo.State.SUCCEEDED)
        for (manual in listOf(false, true)) {
            val immediate = SyncWorkPolicy.immediate(manual)
            val request = OneTimeWorkRequestBuilder<SyncDataJob>().apply {
                immediate.tags.forEach { addTag(it) }
                setInputData(SyncDataJob.selectionData(sync))
                setInitialDelay(1, TimeUnit.DAYS)
            }.build()
            work.enqueueUniqueWork(immediate.name, ExistingWorkPolicy.KEEP, request).result.await()
        }
        File(context.filesDir, "sync-revision").writeText(sync.requestRevision())
        check(active(SyncWorkPolicy.TAG_AUTO).size == 1)
        withTimeout(15000) {
            while (true) {
                val jobs = checkNotNull(PendingJobDiagnostics.collect(context))
                if (jobs.getJSONObject("jobs_by_current_reason").optInt("scheduled_delay") > 0) {
                    check(jobs.getInt("observed") in 1..jobs.getInt("queried"))
                    check(jobs.getInt("queried") <= minOf(32, jobs.getInt("scheduled")))
                    if (Build.VERSION.SDK_INT >= 37) {
                        check(jobs.getInt("jobs_with_stats") > 0)
                        val times = jobs.getJSONObject("accumulated_ms_by_reason")
                        check(times.keys().asSequence().all { times.getLong(it) >= 0L })
                    } else {
                        check(!jobs.has("accumulated_ms_by_reason") && !jobs.has("jobs_with_stats"))
                    }
                    check(!jobs.toString().contains(sync.requestRevision()))
                    break
                }
                delay(250)
            }
        }
    }

    private suspend fun active(name: String) = work.getWorkInfosForUniqueWork(name).await().filterNot { it.state.isFinished }

    @Test
    fun stopOnlyImmediateSync() = runBlocking {
        check(File(context.filesDir, "sync-revision").readText() == sync.requestRevision())
        val periodic = active(SyncWorkPolicy.TAG_AUTO).single().id
        check(active(SyncWorkPolicy.TAG_MANUAL).size == 1 && active(SyncWorkPolicy.TAG_AUTO_NOW).size == 1)
        SyncDataJob.stop(context)
        withTimeout(10000) {
            while (active(SyncWorkPolicy.TAG_MANUAL).isNotEmpty() || active(SyncWorkPolicy.TAG_AUTO_NOW).isNotEmpty()) delay(100)
        }
        check(active(SyncWorkPolicy.TAG_AUTO).single().id == periodic)
        sync.syncService().set(SyncManager.SyncService.NONE.value)
        SyncDataJob.setupTask(context)
        withTimeout(10000) {
            while (active(SyncWorkPolicy.TAG_AUTO).isNotEmpty()) delay(100)
        }
        SyncDataJob.startNow(context, manual = true)
        check(active(SyncWorkPolicy.TAG_MANUAL).isEmpty())
    }
}
// KMK <--
