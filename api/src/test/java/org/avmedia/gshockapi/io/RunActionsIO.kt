package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import org.avmedia.gshockapi.ProgressEvents
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.log.WatchTrafficLog
import timber.log.Timber

// ============================================================================
// Pure Functional Core: Run Actions Detection
// ============================================================================

/**
 * Pure functional core for run actions processing.
 *
 * All methods are pure: no mutable state, no side effects.
 * Handles run actions trigger detection.
 */
@RequiresApi(Build.VERSION_CODES.O)
object RunActionsIOFunctional {
    /**
     * Pure validator: Checks if the run actions trigger signal was received.
     *
     * Protocol: Always-connected watches emit "0x0A 02" when user interacts.
     * This signal indicates that the watch wants the app to run synchronization actions
     * (set time, update calendar, etc).
     *
     * No side effects - simple comparison.
     */
    fun isRunActionsTrigger(data: String): Boolean = data == "0x0A 02" && WatchInfo.alwaysConnected

    /**
     * The watch's own "Phone finder" (Move family): the virtual Immediate Alert Level, class 0x0A. "0x0A 02" is the
     * high alert (ring the phone), "0x0A 00" the end of the alert. Null for any other frame or watch.
     */
    fun findPhoneRequest(data: String): Boolean? =
        if (WatchInfo.alwaysConnected || !WatchInfo.isMoveFamily(WatchInfo.name)) {
            null
        } else {
            when (data) {
                "0x0A 02" -> true
                "0x0A 00" -> false
                else -> null
            }
        }
}

// ============================================================================
// Imperative Shell: Side Effects & State Management
// ============================================================================

/**
 * Run Actions IO handler.
 *
 * Detects when an always-connected watch triggers the run actions signal.
 * This causes the app to synchronize time, calendar, and other data with the watch.
 * Uses pure functional core for trigger detection.
 */
@RequiresApi(Build.VERSION_CODES.O)
object RunActionsIO {
    private data class State(
        val lastRequest: String = "",
    )

    private var state = State()

    suspend fun request(): String {
        state = state.copy(lastRequest = "RUN_ACTIONS")
        return state.lastRequest
    }

    fun onReceived(data: String) {
        RunActionsIOFunctional.findPhoneRequest(data)?.let { ring ->
            WatchTrafficLog.recordButton(
                code = 0x0A,
                label = if (ring) "Watch phone finder -> ring" else "Watch phone finder -> stop",
                hex = data,
                success = true,
                detail = "Find phone (model=${WatchInfo.model})",
            )
            ProgressEvents.onNext(if (ring) "FindPhone" else "FindPhoneStop")
            return
        }
        // Use pure function to check if this is a run actions trigger
        if (RunActionsIOFunctional.isRunActionsTrigger(data)) {
            Timber.i("Run actions triggered by always-connected watch")
            WatchTrafficLog.recordButton(
                code = 0x0A,
                label = "Watch 0x0A trigger -> RunActions",
                hex = data,
                success = true,
                detail = "Accepted (alwaysConnected=${WatchInfo.alwaysConnected})",
            )
            ProgressEvents.onNext("RunActions")
        } else {
            WatchTrafficLog.recordButton(
                code = 0x0A,
                label = "Watch 0x0A ignored",
                hex = data,
                success = false,
                detail = "Ignored (alwaysConnected=${WatchInfo.alwaysConnected}, model=${WatchInfo.model})",
            )
        }
    }
}
