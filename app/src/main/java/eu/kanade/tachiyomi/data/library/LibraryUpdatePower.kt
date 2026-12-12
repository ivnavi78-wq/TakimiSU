package eu.kanade.tachiyomi.data.library

// KMK -->
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import kotlinx.serialization.Serializable

/** Anonymous terminal results. A request crossing a transition belongs to the state at completion. */
@Serializable
internal data class LibraryPowerWindow(
    val elapsedMillis: Long,
    val successful: Int,
    val failed: Int,
    val timedOut: Int,
    val deferred: Int,
    val skipped: Int,
) {
    val successesPerMinute: Double? get() = if (elapsedMillis > 0) successful * 60_000.0 / elapsedMillis else null

    operator fun plus(other: LibraryPowerWindow) = LibraryPowerWindow(
        elapsedMillis + other.elapsedMillis,
        successful + other.successful,
        failed + other.failed,
        timedOut + other.timedOut,
        deferred + other.deferred,
        skipped + other.skipped,
    )

    operator fun minus(other: LibraryPowerWindow) = LibraryPowerWindow(
        elapsedMillis - other.elapsedMillis,
        successful - other.successful,
        failed - other.failed,
        timedOut - other.timedOut,
        deferred - other.deferred,
        skipped - other.skipped,
    )
}

@Serializable
internal data class LibraryPowerSplit(val interactive: LibraryPowerWindow, val nonInteractive: LibraryPowerWindow)

@Serializable
internal data class LibraryPowerReport(
    val windows: LibraryPowerSplit,
    val deepSleepMillis: Long,
    val idleModeMillis: Long,
    val powerSaveMillis: Long,
    val transitions: Int,
)

/** Runs under the receiver lock. Only screen/power transitions and the final snapshot require work. */
internal class LibraryPowerCounter(
    private var state: State,
    private val startedUptime: Long,
) {
    data class State(val interactive: Boolean, val idle: Boolean, val powerSave: Boolean)

    private class Counter {
        private var previous = LibraryPowerWindow(0, 0, 0, 0, 0, 0)
        private var off = previous

        fun record(interactive: Boolean, total: LibraryPowerWindow) {
            if (!interactive) off += total - previous
            previous = total
        }

        fun split() = LibraryPowerSplit(previous - off, off)
    }

    private val queue = Counter()
    private val sources = mutableMapOf<Long, Counter>()
    private var elapsed = 0L
    private var idle = 0L
    private var powerSave = 0L
    private var transitions = 0

    fun record(snapshot: LibraryUpdateLiveProgress.Snapshot, next: State = state) {
        val delta = snapshot.elapsedMillis - elapsed
        if (state.idle) idle += delta
        if (state.powerSave) powerSave += delta
        elapsed = snapshot.elapsedMillis
        queue.record(
            state.interactive,
            LibraryPowerWindow(elapsed, snapshot.successful, snapshot.failed, snapshot.sources.sumOf { it.timedOut }, snapshot.deferred, snapshot.skipped),
        )
        for (source in snapshot.sources) {
            sources.getOrPut(source.id) { Counter() }.record(
                state.interactive,
                LibraryPowerWindow(source.elapsedMillis, source.successful, source.failed, source.timedOut, source.deferred, source.skipped),
            )
        }
        if (state.interactive != next.interactive) transitions++
        state = next
    }

    fun report(uptime: Long) = LibraryPowerReport(
        queue.split(),
        (elapsed - (uptime - startedUptime)).coerceIn(0L, elapsed),
        idle,
        powerSave,
        transitions,
    )

    fun source(id: Long) = sources[id]?.split()
}

/** No polling or extra wake lock. Never retain the source keys in the serialized report. */
internal class LibraryUpdatePower private constructor(
    private val context: Context,
    private val power: PowerManager,
) : BroadcastReceiver() {
    private var counter: LibraryPowerCounter? = null

    private fun state() = LibraryPowerCounter.State(power.isInteractive, power.isDeviceIdleMode, power.isPowerSaveMode)

    @Synchronized
    private fun register(startedUptime: Long) {
        counter = LibraryPowerCounter(state(), startedUptime)
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
            addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
        }
        context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED)
    }

    @Synchronized
    override fun onReceive(context: Context, intent: Intent) {
        val active = counter ?: return
        try {
            val current = liveLibraryUpdate.snapshot() ?: return
            active.record(current, state())
        } catch (_: RuntimeException) {
            counter = null
        }
    }

    fun stop(): LibraryPowerCounter? {
        val result = synchronized(this) {
            val active = counter
            counter = null
            active
        }
        try {
            context.unregisterReceiver(this)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val current = liveLibraryUpdate.snapshot() ?: return null
        result?.record(current)
        return result
    }

    companion object {
        fun start(context: Context, startedUptime: Long): LibraryUpdatePower? = try {
            context.getSystemService(PowerManager::class.java)?.let { manager ->
                LibraryUpdatePower(context.applicationContext, manager).also { it.register(startedUptime) }
            }
        } catch (_: RuntimeException) {
            null
        }
    }
}
// KMK <--
