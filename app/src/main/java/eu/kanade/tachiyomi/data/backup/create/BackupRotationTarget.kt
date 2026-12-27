package eu.kanade.tachiyomi.data.backup.create

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.system.Os
import android.system.OsConstants
import eu.kanade.tachiyomi.data.backup.create.BackupRetentionPolicy.Identity
import eu.kanade.tachiyomi.data.backup.isLocalBackupDocument
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

// KMK -->
/**
 * Only local storage exposes a useful file identity and a same-directory rename. Arbitrary SAF
 * providers may hand us a pipe, reuse a document ID, or implement rename as copy and delete.
 */
internal class BackupRotationTarget(private val resolver: ContentResolver) {
    fun identity(uri: Uri): Identity? {
        val stat = when {
            uri.scheme == ContentResolver.SCHEME_FILE -> Os.lstat(checkNotNull(uri.path))
            uri.isLocalBackupDocument ->
                resolver.openFileDescriptor(uri, "r")?.use { Os.fstat(it.fileDescriptor) } ?: return null
            else -> return null
        }
        if (!OsConstants.S_ISREG(stat.st_mode) || stat.st_nlink != 1L || stat.st_ino <= 0) return null
        return Identity(
            stat.st_dev,
            stat.st_ino,
            stat.st_size,
            stat.st_mtim.tv_sec,
            stat.st_mtim.tv_nsec,
            stat.st_ctim.tv_sec,
            stat.st_ctim.tv_nsec,
        )
    }

    fun remove(uri: Uri, expected: Identity, checkCancelled: () -> Unit): Boolean =
        BackupRetentionPolicy.removeIfUnchanged(
            uri,
            expected,
            checkCancelled,
            ::identity,
            detach = { original ->
                // If killed between rename and delete, leave a visible, recoverable archive outside
                // the auto-rotation namespace. Never unlink the original path after inspecting it.
                val recoveryName = "recovered-${UUID.randomUUID()}.tachibk"
                if (original.scheme == ContentResolver.SCHEME_FILE) {
                    val path = File(checkNotNull(original.path)).toPath()
                    val moved = Files.move(path, path.resolveSibling(recoveryName), StandardCopyOption.ATOMIC_MOVE)
                    Uri.fromFile(moved.toFile())
                } else {
                    DocumentsContract.renameDocument(resolver, original, recoveryName)
                }
            },
            delete = { isolated ->
                if (isolated.scheme == ContentResolver.SCHEME_FILE) {
                    File(checkNotNull(isolated.path)).delete()
                } else {
                    DocumentsContract.deleteDocument(resolver, isolated)
                }
            },
        )
}
// KMK <--
