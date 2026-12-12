package eu.kanade.tachiyomi.ui.category.biometric

import android.content.Context
import android.text.format.DateFormat
import java.util.Date
import java.util.Locale
import java.util.SimpleTimeZone
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

data class TimeRange(private val startTime: Duration, private val endTime: Duration) {
    override fun toString(): String {
        val startHour = startTime.inWholeHours
        val startMinute = (startTime - startHour.hours).inWholeMinutes
        val endHour = endTime.inWholeHours
        val endMinute = (endTime - endHour.hours).inWholeMinutes
        // KMK -->
        return String.format(Locale.ROOT, "%02d:%02d - %02d:%02d", startHour, startMinute, endHour, endMinute)
        // KMK <--
    }

    fun getFormattedString(context: Context): String {
        val startDate = Date(startTime.inWholeMilliseconds)
        val endDate = Date(endTime.inWholeMilliseconds)
        val format = DateFormat.getTimeFormat(context)
        format.timeZone = SimpleTimeZone(0, "UTC")

        return format.format(startDate) + " - " + format.format(endDate)
    }

    fun toPreferenceString(): String {
        return "${startTime.inWholeMinutes},${endTime.inWholeMinutes}"
    }

    // KMK -->
    // The picker stores minutes of the local day. Keep inclusive boundaries, including a one-minute range.
    fun conflictsWith(other: TimeRange): Boolean = startTime in other || other.startTime in this

    operator fun contains(other: Duration): Boolean =
        if (startTime <= endTime) other in startTime..endTime else other >= startTime || other <= endTime
    // KMK <--

    companion object {
        fun fromPreferenceString(timeRange: String): TimeRange? {
            // KMK -->
            val index = timeRange.indexOf(',')
            if (index <= 0) return null
            fun parse(value: String): Duration? = value.toDoubleOrNull()
                ?.takeIf { it >= 0 && it < 1440 && it % 1.0 == 0.0 }
                ?.minutes
            return TimeRange(
                parse(timeRange.substring(0, index)) ?: return null,
                parse(timeRange.substring(index + 1)) ?: return null,
            )
            // KMK <--
        }
    }
}
