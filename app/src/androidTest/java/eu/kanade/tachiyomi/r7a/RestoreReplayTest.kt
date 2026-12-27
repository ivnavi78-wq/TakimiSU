package eu.kanade.tachiyomi.r7a

import android.app.Notification
import android.app.NotificationManager
import android.net.Uri
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.BackoffPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.data.backup.models.BackupCategory
import eu.kanade.tachiyomi.data.backup.models.BackupChapter
import eu.kanade.tachiyomi.data.backup.models.BackupExtensionStore
import eu.kanade.tachiyomi.data.backup.models.BackupFeed
import eu.kanade.tachiyomi.data.backup.models.BackupHistory
import eu.kanade.tachiyomi.data.backup.models.BackupManga
import eu.kanade.tachiyomi.data.backup.models.BackupPreference
import eu.kanade.tachiyomi.data.backup.models.BackupSavedSearch
import eu.kanade.tachiyomi.data.backup.models.BackupSourcePreferences
import eu.kanade.tachiyomi.data.backup.models.IntPreferenceValue
import eu.kanade.tachiyomi.data.backup.models.StringPreferenceValue
import eu.kanade.tachiyomi.data.backup.restore.BackupRestoreJob
import eu.kanade.tachiyomi.data.backup.restore.RestoreCheckpoint
import eu.kanade.tachiyomi.data.backup.restore.RestoreInputStore
import eu.kanade.tachiyomi.data.backup.restore.RestoreOptions
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.sourcePreferences
import eu.kanade.tachiyomi.ui.manga.MangaNotesStore
import eu.kanade.tachiyomi.ui.manga.TakimiBackupManager
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.protobuf.ProtoBuf
import org.junit.Test
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.AndroidPreference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.data.DatabaseHandler
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit

// KMK -->
/** Called in two processes on a disposable installation. The shell kills the first one mid-worker. */
class RestoreReplayTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val section = checkNotNull(InstrumentationRegistry.getArguments().getString("section"))
    private val marker = File(context.filesDir, "replay-ready")
    private val manager = WorkManager.getInstance(context)
    private val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private val store = RestoreInputStore(context)
    private val parser = Injekt.get<ProtoBuf>()
    private val source = 7551234L
    private val key = "restore_replay_sentinel"
    private val prefs = Injekt.get<PreferenceStore>()
    private val site = "https://replay.invalid"
    private val late = section in setOf("app_settings", "source_settings", "extension_stores", "portable_apply", "schedule", "completion", "partial")

    private fun archive(): ByteArray {
        val search = BackupSavedSearch(key, source = source)
        val payload = if (section == "partial") "{" else """{"schemaVersion":2,"mangaMeta":[{"sourceId":$source,"url":"/replay","note":"portable"}]}"""
        val meta = Backup(
            emptyList(),
            backupCategories = listOf(BackupCategory(key, order = 9, id = 9), BackupCategory("extra", order = 10, id = 10, flags = 1)),
            backupSavedSearches = listOf(search),
            backupFeeds = listOf(BackupFeed(source, true, search)),
            backupPreferences = listOf(
                BackupPreference(key, StringPreferenceValue("app")),
                BackupPreference("pref_library_update_interval_key", IntPreferenceValue(24)),
                BackupPreference("backup_interval", IntPreferenceValue(12)),
                BackupPreference(TakimiBackupManager.PORTABLE_SNAPSHOT_PREF_KEY, StringPreferenceValue(payload)),
            ),
            backupSourcePreferences = listOf(
                BackupSourcePreferences("source_$source", listOf(BackupPreference(key, StringPreferenceValue("source")))),
            ),
            backupExtensionStores = listOf(BackupExtensionStore(site, key, null, key, site, null, null, null)),
        )
        val row = BackupManga(
            source,
            "/replay",
            "replay",
            categories = listOf(9L),
            chapters = listOf(BackupChapter("/one", "one", bookmark = true)),
            history = listOf(BackupHistory("/one", 90000, 321)),
        )
        // Metadata-first archive with retired source field, as written by older clients.
        return parser.encodeToByteArray(Backup.serializer(), meta) + byteArrayOf(-94, 6, 2, 8, 1) +
            parser.encodeToByteArray(Backup.serializer(), Backup(listOf(row)))
    }

    @Test
    fun refuseInvalidRequests() = runBlocking<Unit> {
        val input = File(context.filesDir, "would-restore.tachibk").apply { writeBytes(archive()) }
        val uri = Uri.fromFile(input).toString()
        for (data in listOf(
            workDataOf("location_uri" to uri),
            workDataOf("options" to RestoreOptions().asBooleanArray()),
            workDataOf("location_uri" to uri, "options" to BooleanArray(5) { true }),
            workDataOf("location_uri" to uri, "options" to BooleanArray(7) { true }),
            workDataOf("location_uri" to uri, "options" to BooleanArray(6)),
        )) {
            notifications.cancel(Notifications.ID_RESTORE_COMPLETE)
            val request = OneTimeWorkRequestBuilder<BackupRestoreJob>().setInputData(data).build()
            manager.enqueue(request).result.await()
            withTimeout(30_000) {
                val result = manager.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true }
                check(result?.state == WorkInfo.State.FAILED)
                while (notifications.activeNotifications.none { it.id == Notifications.ID_RESTORE_COMPLETE }) delay(100)
            }
            val message = notifications.activeNotifications.single { it.id == Notifications.ID_RESTORE_COMPLETE }
            check(
                message.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() ==
                    context.stringResource(MR.strings.restoring_backup_error),
            )
            check(!store.file(request.id).exists() && !store.progress(request.id).baseFile.exists())
        }
        check(scalar("SELECT count(*) FROM mangas WHERE source=$source") == 0L)
        check(scalar("SELECT count(*) FROM categories WHERE name='$key'") == 0L)
        check(key !in prefs.getAll())
    }

    @Test
    fun pauseWorker() = runBlocking<Unit> {
        val input = File(context.filesDir, "legacy.tachibk").apply { writeBytes(archive()) }
        val request = OneTimeWorkRequestBuilder<BackupRestoreJob>()
            .addTag("BackupRestore")
            .setBackoffCriteria(BackoffPolicy.LINEAR, 10, TimeUnit.SECONDS)
            .setInputData(workDataOf("location_uri" to Uri.fromFile(input).toString(), "options" to RestoreOptions().asBooleanArray()))
            .build()
        val boundary = when (section) {
            "changed_input", "changed_owner" -> "library"
            "partial" -> "app_settings"
            else -> section
        }
        RestoreCheckpoint.afterCommit = { id, name ->
            if (id == request.id && name == boundary) {
                if (late) {
                    val setting = prefs.getString(key)
                    check(setting.get() == "app")
                    check(setting is AndroidPreference<String> && setting.setCommitted("edited"))
                }
                check(store.progress(id).baseFile.isFile)
                if (section == "completion") {
                    withTimeout(10_000) {
                        while (notifications.activeNotifications.none { it.id == Notifications.ID_RESTORE_COMPLETE }) delay(50)
                        notifications.cancel(Notifications.ID_RESTORE_COMPLETE)
                        while (notifications.activeNotifications.any { it.id == Notifications.ID_RESTORE_COMPLETE }) delay(50)
                    }
                } else {
                    check(notifications.activeNotifications.none { it.id == Notifications.ID_RESTORE_COMPLETE })
                }
                if (section == "changed_owner") {
                    Injekt.get<DatabaseHandler>().await(true) {
                        Injekt.get<SqlDriver>().execute(null, "UPDATE local_edit_owner SET database_id=lower(hex(randomblob(16)))", 0).value
                    }
                }
                val replacement = Backup(listOf(BackupManga(source, "/wrong", "wrong")))
                input.writeBytes(parser.encodeToByteArray(Backup.serializer(), replacement))
                if (section == "changed_input") store.file(id).writeBytes(input.readBytes())
                check(manager.getWorkInfoById(id).await()?.state == WorkInfo.State.RUNNING)
                marker.writeText("$id ${Process.myPid()} $section")
                awaitCancellation()
            }
        }
        manager.enqueueUniqueWork("BackupRestore", ExistingWorkPolicy.KEEP, request).result.await()
        val finished = withTimeout(100_000) { manager.getWorkInfoByIdFlow(request.id).first { it?.state?.isFinished == true } }
        error("Worker ended before kill at $section: ${finished?.state}")
    }

    private suspend fun scalar(sql: String) = Injekt.get<DatabaseHandler>().await {
        Injekt.get<SqlDriver>().executeQuery(null, sql, { rows ->
            check(rows.next().value)
            QueryResult.Value(checkNotNull(rows.getLong(0)))
        }, 0).value
    }

    @Test
    fun recoverWorker() = runBlocking<Unit> {
        val (work, pid, boundary) = marker.readText().split(" ")
        check(boundary == section && Process.myPid() != pid.toInt())
        val id = UUID.fromString(work)
        val rejected = section == "changed_input" || section == "changed_owner"
        val failed = rejected || section == "partial"
        // Do not enqueue anything here. WorkManager must recover the original work itself.
        val result = withTimeout(100_000) { manager.getWorkInfoByIdFlow(id).first { it?.state?.isFinished == true } }
        check(result?.state == if (failed) WorkInfo.State.FAILED else WorkInfo.State.SUCCEEDED) { "Unexpected result $result" }
        check(manager.getWorkInfosForUniqueWork("BackupRestore").await().single().id == id)
        val expected = context.stringResource(if (failed) MR.strings.restoring_backup_error else MR.strings.restore_completed)
        withTimeout(15_000) {
            while ((section != "completion" && notifications.activeNotifications.none { it.id == Notifications.ID_RESTORE_COMPLETE }) ||
                notifications.activeNotifications.any { it.id == Notifications.ID_RESTORE_PROGRESS }
            ) {
                delay(100)
            }
            while (store.file(id).exists() || store.progress(id).baseFile.exists()) delay(100)
        }
        if (section == "completion") {
            check(notifications.activeNotifications.none { it.id == Notifications.ID_RESTORE_COMPLETE })
        } else {
            val notice = notifications.activeNotifications.single { it.id == Notifications.ID_RESTORE_COMPLETE }
            check(notice.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == expected)
        }
        check(prefs.getAll()["categorized_display"] == true)
        check(scalar("SELECT count(*) FROM mangas WHERE source=$source") == 1L)
        val owner = scalar("SELECT _id FROM mangas WHERE source=$source AND url='/replay'")
        check(scalar("SELECT count(*) FROM categories WHERE name='$key'") == 1L)
        check(scalar("SELECT count(*) FROM mangas_categories WHERE manga_id=$owner") == 1L)
        check(scalar("SELECT count(*) FROM chapters WHERE manga_id=$owner AND bookmark=1") == 1L)
        val history = "FROM history JOIN chapters ON history.chapter_id=chapters._id WHERE chapters.manga_id=$owner"
        check(scalar("SELECT count(*) $history") == 1L && scalar("SELECT history.time_read $history") == 321L)
        val rows = if (rejected) 0L else 1L
        check(scalar("SELECT count(*) FROM saved_search WHERE source=$source") == rows)
        check(scalar("SELECT count(*) FROM feed_saved_search WHERE source=$source") == rows)
        check(scalar("SELECT count(*) FROM extension_store WHERE index_url='$site/repo.json'") == rows)
        check(
            prefs.getAll()[key] == if (rejected) {
                null
            } else if (late) {
                "edited"
            } else {
                "app"
            },
        )
        check(sourcePreferences("source_$source").getString(key, null) == if (rejected) null else "source")
        if (!rejected) {
            for (name in listOf("LibraryUpdate-auto", "BackupCreator")) {
                check(manager.getWorkInfosForUniqueWork(name).await().count { !it.state.isFinished } == 1) { "Missing schedule: $name" }
            }
        }
        MangaNotesStore.ensureLoaded()
        check(MangaNotesStore.notesMap.value[owner] == if (failed) null else "portable")
    }
}
// KMK <--
