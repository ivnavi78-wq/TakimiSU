package eu.kanade.tachiyomi.ui.category.biometric

import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

// KMK -->
class TimeRangeTest {
    @Test
    fun overnightWindowRetainsBothEnds() {
        val night = TimeRange(22.hours, 6.hours)
        check(22.hours in night && 1439.minutes in night && 0.minutes in night && 6.hours in night)
        check(361.minutes !in night && 1319.minutes !in night)
        check(TimeRange.fromPreferenceString(night.toPreferenceString()) == night)
    }

    @Test
    fun conflictsAreSymmetricForContainmentMidnightAndSharedMinutes() {
        val night = TimeRange(22.hours, 6.hours)
        for (other in listOf(TimeRange(1.hours, 2.hours), TimeRange(6.hours, 9.hours), TimeRange(23.hours, 3.hours))) {
            check(night.conflictsWith(other) && other.conflictsWith(night))
        }
        check(!night.conflictsWith(TimeRange(7.hours, 21.hours)))
        val point = TimeRange(7.hours, 7.hours)
        check(7.hours in point && 421.minutes !in point)
    }

    @Test
    fun preferencesRejectInvalidClocksAndReadOlderIntegerDecimals() {
        check(TimeRange.fromPreferenceString("65.0,75.0") == TimeRange(65.minutes, 75.minutes))
        for (raw in listOf("", "x", "1.2,3", "-1,60", "0,1440", "NaN,1", "1,Infinity", "5,4,3")) {
            check(TimeRange.fromPreferenceString(raw) == null)
        }
    }
}
// KMK <--
