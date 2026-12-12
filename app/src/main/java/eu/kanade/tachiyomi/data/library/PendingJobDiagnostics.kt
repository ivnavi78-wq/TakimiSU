package eu.kanade.tachiyomi.data.library

import android.app.job.JobScheduler
import android.content.Context
import android.os.Build
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.json.JSONObject

// KMK -->
/** On-demand snapshot across this application's namespaces, including WorkManager.
 * Reasons may overlap. Neither counts nor durations are attributable to a particular update.
 */
internal object PendingJobDiagnostics {
    private const val MAX_JOBS = 32

    suspend fun collect(context: Context): JSONObject? {
        val scheduler = context.getSystemService(JobScheduler::class.java) ?: return null
        val groups = scheduler.pendingJobsInAllNamespaces
        val scheduled = groups.values.sumOf { it.size }
        val current = mutableMapOf<String, Int>()
        val durations = mutableMapOf<String, Long>()
        var queried = 0
        var observed = 0
        var measured = 0
        for ((name, jobs) in groups) {
            val owner = if (name.isNullOrEmpty()) scheduler else scheduler.forNamespace(name)
            for (job in jobs) {
                if (queried >= MAX_JOBS) break
                currentCoroutineContext().ensureActive()
                queried++
                try {
                    val reasons = owner.getPendingJobReasons(job.id)
                    if (JobScheduler.PENDING_JOB_REASON_INVALID_JOB_ID in reasons) continue
                    observed++
                    for (key in reasons.map(::label).distinct()) current[key] = (current[key] ?: 0) + 1
                    if (Build.VERSION.SDK_INT >= 37) {
                        val stats = owner.getPendingJobReasonStats(job.id)
                        measured++
                        for ((reason, duration) in stats) {
                            val key = label(reason)
                            durations[key] = (durations[key] ?: 0L) + duration.toMillis()
                        }
                    }
                } catch (_: IllegalArgumentException) {
                    // Work finished or was replaced after enumeration. Keep the other observations.
                }
            }
            if (queried >= MAX_JOBS) break
        }
        return JSONObject()
            .put("scheduled", scheduled)
            .put("queried", queried)
            .put("observed", observed)
            .put("jobs_by_current_reason", JSONObject(current))
            .apply {
                if (Build.VERSION.SDK_INT >= 37) {
                    put("jobs_with_stats", measured)
                    put("accumulated_ms_by_reason", JSONObject(durations))
                }
            }
    }

    private fun label(reason: Int): String = when (reason) {
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_MINIMUM_LATENCY -> "scheduled_delay"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CONNECTIVITY -> "connectivity"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_CHARGING -> "charging"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_BATTERY_NOT_LOW -> "battery"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_STORAGE_NOT_LOW -> "storage"
        JobScheduler.PENDING_JOB_REASON_CONSTRAINT_DEVICE_IDLE -> "idle"
        JobScheduler.PENDING_JOB_REASON_QUOTA -> "quota"
        JobScheduler.PENDING_JOB_REASON_BACKGROUND_RESTRICTION -> "background_restriction"
        JobScheduler.PENDING_JOB_REASON_APP_STANDBY -> "standby"
        JobScheduler.PENDING_JOB_REASON_APP -> "app"
        JobScheduler.PENDING_JOB_REASON_USER -> "user"
        JobScheduler.PENDING_JOB_REASON_DEVICE_STATE -> "device_state"
        JobScheduler.PENDING_JOB_REASON_JOB_SCHEDULER_OPTIMIZATION -> "scheduler"
        JobScheduler.PENDING_JOB_REASON_EXECUTING -> "running"
        JobScheduler.PENDING_JOB_REASON_UNDEFINED -> "unspecified"
        else -> "other"
    }
}
// KMK <--
