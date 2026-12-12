package eu.kanade.tachiyomi.util

import android.app.AlertDialog
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume

private val crashCategories = setOf(
    "none", "memory", "stack_overflow", "cancelled", "io", "security",
    "state", "argument", "null_reference", "other",
)

internal class RecordedCrash(category: String) : Throwable() {
    val category = category.takeIf { it in crashCategories } ?: "other"
    override val message: String get() = this.category
}

/** Only explicitly allowed fields. Never include exception messages, paths or identifiers. */
internal fun crashCategory(error: Throwable?): String = when (error) {
    null -> "none"
    is RecordedCrash -> error.category
    is OutOfMemoryError -> "memory"
    is StackOverflowError -> "stack_overflow"
    is CancellationException -> "cancelled"
    is java.io.IOException -> "io"
    is SecurityException -> "security"
    is IllegalStateException -> "state"
    is IllegalArgumentException -> "argument"
    is NullPointerException -> "null_reference"
    else -> "other"
}

class CrashLogUtil(private val context: Context) {

    suspend fun dumpLogs(exception: Throwable? = null) {
        // KMK -->
        val report = if (exception == null) getDebugInfo() else getDebugInfo() + "\nError category: ${crashCategory(exception)}\n"
        // KMK <--
        try {
            if (!confirmShare(report)) return
            val file = withContext(Dispatchers.IO) {
                val directory = File(context.cacheDir, "safe_crash_reports")
                check(directory.isDirectory || directory.mkdirs())
                val cutoff = System.currentTimeMillis() - 86_400_000L
                directory.listFiles()?.filter { it.name.startsWith("report-") && it.lastModified() < cutoff }
                    ?.forEach { it.delete() }
                File.createTempFile("report-", ".txt", directory).apply { writeText(report) }
            }
            withContext(Dispatchers.Main) {
                context.startActivity(file.getUriCompat(context).toShareIntent(context, "text/plain"))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            withContext(Dispatchers.Main) { context.toast("Failed to prepare report") }
        }
    }

    private suspend fun confirmShare(report: String): Boolean = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { continuation ->
            var approved = false
            val dialog = AlertDialog.Builder(context)
                .setTitle("Диагностический отчёт / Diagnostic report")
                .setMessage(report)
                .setPositiveButton("Поделиться / Share") { _, _ -> approved = true }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnDismissListener {
                if (continuation.isActive) continuation.resume(approved)
            }
            continuation.invokeOnCancellation {
                Handler(Looper.getMainLooper()).post { dialog.dismiss() }
            }
            dialog.show()
        }
    }

    fun getDebugInfo(): String = """
        App version: ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})
        Build commit: ${BuildConfig.COMMIT_SHA}
        Android SDK: ${Build.VERSION.SDK_INT}
    """.trimIndent()
}
