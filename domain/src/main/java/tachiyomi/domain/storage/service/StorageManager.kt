package tachiyomi.domain.storage.service

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withContext
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import java.io.File

class StorageManager(
    private val context: Context,
    storagePreferences: StoragePreferences,
) {

    private val scope = CoroutineScope(Dispatchers.IO)

    // KMK -->
    @Volatile
    private var baseDir: UniFile?

    private val _changes = MutableSharedFlow<Unit>(replay = 1)
    val changes = _changes.asSharedFlow()

    init {
        val initial = storagePreferences.location()
        baseDir = getBaseDir(initial.uri)
        storagePreferences.changesSince(initial)
            .onEach { location ->
                val parent = getBaseDir(location.uri)
                baseDir = parent
                try {
                    parent?.createDirectory(AUTOMATIC_BACKUPS_PATH)
                    parent?.createDirectory(LOCAL_SOURCE_PATH)
                    parent?.createDirectory(DOWNLOADS_PATH)?.let {
                        DiskUtil.createNoMediaFile(it, context)
                    }
                } catch (_: SecurityException) {
                    // The provider can revoke a grant between discovery and directory creation.
                    baseDir = null
                }
                _changes.emit(Unit)
            }
            .launchIn(scope)
    }

    private fun getBaseDir(uri: String): UniFile? = try {
        UniFile.fromUri(context, uri.toUri())?.takeIf { it.isAccessibleDirectory }
    } catch (_: SecurityException) {
        null
    }
    // KMK <--

    fun getAutomaticBackupsDirectory(): UniFile? {
        return baseDir?.createDirectory(AUTOMATIC_BACKUPS_PATH)
    }

    fun getDownloadsDirectory(): UniFile? {
        return baseDir?.createDirectory(DOWNLOADS_PATH)
    }

    fun getLocalSourceDirectory(): UniFile? {
        return baseDir?.createDirectory(LOCAL_SOURCE_PATH)
    }

    // SY -->
    fun getLogsDirectory(): UniFile? {
        return baseDir?.createDirectory(LOGS_PATH)
    }
    // SY <--

    companion object {
        // KMK -->
        /**
         * Extension property to check if a UniFile is an accessible directory
         */
        val UniFile.isAccessibleDirectory: Boolean
            get() = exists() && isDirectory && canWrite() && canRead()

        /**
         * Call FilePicker to allow access to storage or request All Files Access Permission if not available.
         */
        suspend fun allowAccessStorage(
            context: Context,
            storage: StoragePreferences,
            pickStorageLocation: () -> Unit,
        ) {
            try {
                val documentTreeIntent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
                if (isIntentAvailable(context, documentTreeIntent)) {
                    pickStorageLocation()
                } else {
                    handleStoragePermission(context, storage)
                }
            } catch (e: ActivityNotFoundException) {
                fallbackToScopedStorage(context, storage)
            }
        }

        /**
         * Use the existing all-files settings fallback only on devices without a document picker.
         */
        private suspend fun handleStoragePermission(
            context: Context,
            storage: StoragePreferences,
        ) {
            if (Environment.isExternalStorageManager()) {
                updateStoragePreference(context, storage)
            } else {
                requestManageExternalStoragePermission(context)
            }
        }

        private fun requestManageExternalStoragePermission(context: Context) {
            try {
                context.startActivity(
                    Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:${context.packageName}".toUri()),
                )
            } catch (_: ActivityNotFoundException) {
                context.startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
            }
        }

        /**
         * Update storage preference with the selected directory
         */
        private suspend fun updateStoragePreference(
            context: Context,
            storage: StoragePreferences,
        ) {
            withContext(Dispatchers.IO) {
                UniFile.fromUri(context, storage.baseStorageDirectory().get().toUri())?.let {
                    it.mkdir()
                    if (it.isAccessibleDirectory) storage.selectDirectory(it.uri.toString())
                }
            }
        }

        /**
         * Fallback to scoped storage if no other options are available
         */
        private suspend fun fallbackToScopedStorage(
            context: Context,
            storage: StoragePreferences,
        ) {
            val fallbackDir = File(context.getExternalFilesDir(null) ?: context.filesDir, context.stringResource(MR.strings.app_name))
            val ready = withContext(Dispatchers.IO) {
                (fallbackDir.isDirectory || fallbackDir.mkdirs()) && fallbackDir.canRead() && fallbackDir.canWrite()
            }
            if (!ready) {
                context.toast(MR.strings.file_picker_error)
                return
            }
            storage.selectDirectory(fallbackDir.toUri().toString())
            context.toast("Using default directory: ${fallbackDir.absolutePath}")
        }

        /**
         * Used to check if system is able to open contract [ActivityResultContracts.OpenDocumentTree]
         * by checking if intent [Intent.ACTION_OPEN_DOCUMENT_TREE] is available and not being stub (on Android TV)
         */
        private fun isIntentAvailable(context: Context, intent: Intent): Boolean {
            val packageManager = context.packageManager
            // Android TV: ResolveInfo{c236166 com.android.tv.frameworkpackagestubs/.Stubs$DocumentsStub m=0x108000 userHandle=UserHandle{0}}
            val flags = PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
            val resolveInfo = packageManager.queryIntentActivities(intent, flags)
            return resolveInfo.any {
                it.activityInfo.packageName != null && it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs"
            }
        }
        // KMK <--
    }
}

private const val AUTOMATIC_BACKUPS_PATH = "autobackup"
private const val DOWNLOADS_PATH = "downloads"
private const val LOCAL_SOURCE_PATH = "local"

// SY -->
private const val LOGS_PATH = "logs"
// SY <--
