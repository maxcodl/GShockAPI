package org.avmedia.gshockapi.model

import androidx.annotation.Keep
import java.time.LocalDateTime

/**
 * Represents a single hourly activity record from the lifelog.
 */
@Keep
data class ActivityPeriod(
    val index: Int,
    val steps: Int?,
    val intensity: IntArray,
    val distanceMeters: Int? = null,
)

/** Steps (and kcal, when sent) of one hour that starts at [start], phone-local time. */
@Keep
data class HourSteps(val start: LocalDateTime, val steps: Int, val kcal: Int?)

/**
 * ABL-100WE life-log record.
 *
 * `hourlySteps` contains the accumulated steps per interval.
 * `dailyHistory` contains the 14 daily step slots.
 * `dailyDistances` contains the matching daily distance slots.
 * `null` represents the watch's unavailable sentinel rather than a genuine zero-step period.
 */
@Keep
data class StepCounterData(
    val timestamp: LocalDateTime? = null,
    val dayOfWeek: Int? = null,
    val month: Int? = null,
    val dayOfMonth: Int? = null,
    val hourlySteps: List<Int?>,
    val dailyHistory: List<Int?>,
    val dailyDistances: List<Int?> = emptyList(),
    val currentDaySteps: Int?,
    val distanceMeters: Int? = null,
    val pendingDistanceMeters: Int? = null,
    val totalDistanceMeters: Int? = null,
    val bcdTotalSteps: Int? = null,
    // Detailed ABL-100 lifelog data
    val hourlyIntensities: List<IntArray> = emptyList(),
    val pendingIntensity: IntArray = intArrayOf(),
    val committedDistances: List<Int> = emptyList(),
    // Friendly representations
    val hourlyIntervals: List<ActivityPeriod> = emptyList(),
    val hourlyByHour: List<Int?> = emptyList(),
    val raw: ByteArray? = null,
    val warnings: List<String> = emptyList(),
    // DW-H5600 health data (energy, heart rate, goal). Null for ABL-100 and other watches.
    val h5600: H5600HealthData? = null,
    /** Today's energy in kcal as counted by the watch itself (GBD-200 style Move watches). Null if not sent. */
    val watchKcal: Int? = null,
    /** Finished hours the watch still holds, newest first, in phone-local time (GBD-200 style Move watches). */
    val pastHours: List<HourSteps> = emptyList(),
) {
    companion object {
        fun unavailable() =
            StepCounterData(
                timestamp = null,
                dayOfWeek = 0,
                month = 0,
                dayOfMonth = 0,
                hourlySteps = emptyList(),
                dailyHistory = emptyList(),
                dailyDistances = emptyList(),
                currentDaySteps = null,
                distanceMeters = null,
                pendingDistanceMeters = null,
                totalDistanceMeters = null,
                bcdTotalSteps = null,
                raw = null,
                warnings = listOf("step counter unavailable"),
            )
    }
}
