package org.avmedia.gshockapi.io

import CachedIO
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import org.avmedia.gshockapi.log.WatchTrafficLog
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber

// ============================================================================
// Pure Functional Core: Button Press Detection
// ============================================================================

/**
 * Pure functional core for button press detection.
 *
 * All methods are pure: no mutable state, no side effects.
 * Handles button code parsing and identification.
 */
@RequiresApi(Build.VERSION_CODES.O)
object ButtonPressedIOFunctional {
    /**
     * Pure parser: Identifies which button was pressed.
     *
     * Protocol format:
     * [8] - Button code:
     *     0-1   = LOWER_LEFT
     *     2, 11 = FIND_PHONE
     *     3     = NO_BUTTON (auto-time set, no physical button)
     *     4, 12 = LOWER_RIGHT (get time / action)
     *     0xA, 0xD, 0xE = ALWAYS_CONNECTED_CONNECTION
     *
     * Example data:
     *   RIGHT BUTTON: 0x10 17 62 07 38 85 CD 7F ->04<- 03 0F FF FF FF FF 24 00 00 00
     *   LEFT BUTTON:  0x10 17 62 07 38 85 CD 7F ->01<- 03 0F FF FF FF FF 24 00 00 00
     *   RESET:        0x10 17 62 16 05 85 dd 7f ->00<- 03 0f ff ff ff ff 24 00 00 00
     *   AUTO-TIME:    0x10 17 62 16 05 85 dd 7f ->03<- 03 0f ff ff ff ff 24 00 00 00
     *   FIND PHONE:   0x10 07 7A 29 33 A1 C6 7F ->02<- 03 0F FF FF FF FF 24 00 00 00
     */
    fun parseButtonPress(data: String): Result<IO.WatchButton> =
        runCatching {
            if (data.isEmpty()) {
                throw IllegalArgumentException("Empty button data")
            }

            val bleIntArr = Utils.toIntArray(data)
            if (bleIntArr.size < 19) {
                throw IllegalArgumentException("Button data too short: ${bleIntArr.size} bytes (need 19)")
            }

            val pressedButton = bleIntArr[8]
            when (pressedButton) {
                in 0..1 -> IO.WatchButton.LOWER_LEFT
                2, 11 -> IO.WatchButton.FIND_PHONE // 11: the same request on an always-linked watch
                3 -> IO.WatchButton.NO_BUTTON // auto time set, no physical button pressed
                4, 12 -> IO.WatchButton.LOWER_RIGHT // 12: "get time" on an always-linked watch
                else -> {
                    // For always-connected watches, check if 0b1000 bit is set
                    // Possible values: 0xA, 0xB, 0xD, 0xE all have bit 3 set
                    val alwaysRunningMask = 0b1000
                    if (pressedButton and alwaysRunningMask != 0) {
                        IO.WatchButton.ALLAYS_CONNECTED_CONNECTION
                    } else {
                        IO.WatchButton.LOWER_LEFT
                    }
                }
            }
        }

    /**
     * Pure parser: the raw "kind of connection" byte, [8], or null if the data is too short.
     */
    fun parseConnectionKind(data: String): Int? =
        runCatching { Utils.toIntArray(data) }
            .getOrNull()
            ?.takeIf { it.size >= 19 }
            ?.get(8)

    /**
     * Pure: a readable name for the kind-of-connection byte (class 0x10, byte 8; byte 7 of the value after the class).
     * 0-8 and 17 are part-time links (the watch connects, does its job, drops the link); 9-14 are the same reasons on a
     * watch that keeps the link ("always connect"). 128 is the first link after a watch BLE firmware update.
     */
    fun connectionKindName(kind: Int?): String =
        when (kind) {
            null -> "unknown"
            0 -> "pairing"
            1 -> "reconnect"
            2 -> "find phone"
            3 -> "auto time sync"
            4 -> "get time"
            5 -> "reconnect, settings return"
            6 -> "stopwatch data"
            7 -> "location indicator"
            8 -> "mission log"
            9 -> "pairing, always connect"
            10 -> "reconnect, always connect"
            11 -> "find phone, always connect"
            12 -> "get time, always connect"
            13 -> "watch woke from sleep, always connect"
            14 -> "watch back after link loss, always connect"
            17 -> "fish log"
            128 -> "reconnect after BLE update"
            else -> "not known ($kind)"
        }
}

// ============================================================================
// Imperative Shell: Side Effects & State Management
// ============================================================================

/**
 * Button Press IO handler with state management.
 *
 * Detects which watch button was pressed and provides access to the last button state.
 * Uses pure functional core for all button code parsing.
 */
@RequiresApi(Build.VERSION_CODES.O)
object ButtonPressedIO {
    private data class State(
        val lastKnownButton: IO.WatchButton = IO.WatchButton.INVALID,
        val connectionKind: Int? = null,
        val deferredResult: CompletableDeferred<IO.WatchButton>? = null,
    )

    private var state = State()

    /** The last valid 0x10 answer and when it came. The connection setup and init read the same answer: one read, both use it. */
    private data class Answer(val button: IO.WatchButton, val at: Long)

    @Volatile private var answer: Answer? = null

    @Volatile var clock: () -> Long = System::currentTimeMillis

    /** An answer this old is not shared any more: init asks again. */
    const val SHARE_WINDOW_MS = 30_000L

    fun forgetAnswer() {
        answer = null
    }

    private fun freshAnswer(): IO.WatchButton? = answer?.takeIf { clock() - it.at in 0..SHARE_WINDOW_MS }?.button

    suspend fun request(): IO.WatchButton {
        Timber.i("Button info request started (0x10)")
        // Always ask the watch: a value cached for an earlier watch must not answer for this one.
        CachedIO.remove("10")
        return CachedIO.request("10") { key ->
            val shared = freshAnswer()
            if (shared != null) {
                // The kind of connection came with that same answer and stays as it was read.
                Timber.i("Button info already received on this link: $shared")
                shared
            } else {
                resetConnectionKind()
                val deferred = CompletableDeferred<IO.WatchButton>()
                synchronized(this) {
                    if (state.deferredResult != null) {
                        Timber.w("BTN_TEST replacing a pending button request; the earlier one can no longer be answered")
                    }
                    state = state.copy(deferredResult = deferred)
                    Timber.i("BTN_TEST request pending=true")
                }
                try {
                    Timber.i("Sending button info request (0x$key)")
                    IO.request(key)
                    deferred.await()
                } finally {
                    synchronized(this) {
                        if (state.deferredResult === deferred) {
                            state = state.copy(deferredResult = null)
                        }
                    }
                }
            }
        }.also { button ->
            state = state.copy(lastKnownButton = button)
            Timber.i("Button info request completed: $button")
        }
    }

    fun get(): IO.WatchButton = state.lastKnownButton

    /**
     * The raw kind of connection reported by the watch for the current connection,
     * or null if it has not been read yet.
     */
    fun getConnectionKind(): Int? = state.connectionKind

    fun resetConnectionKind() {
        synchronized(this) {
            state = state.copy(connectionKind = null)
        }
    }

    fun put(value: Any) {
        CachedIO.put("10", value)
    }

    fun onReceived(data: String) {
        Timber.i("Button info response received: $data")
        val kind = ButtonPressedIOFunctional.parseConnectionKind(data)
        synchronized(this) {
            state = state.copy(connectionKind = kind)
        }
        // Use pure function to parse button press
        ButtonPressedIOFunctional.parseButtonPress(data)
            .fold(
                onSuccess = { button ->
                    WatchTrafficLog.recordButton(
                        code = 0x10,
                        label = "Watch button 0x10 -> ${button.name}",
                        hex = data,
                        success = button != IO.WatchButton.INVALID,
                        detail = "Connection kind byte[8]=${kind?.let { "$it (0x%02X)".format(it) } ?: "?"}: " +
                            ButtonPressedIOFunctional.connectionKindName(kind),
                    )
                    answer = Answer(button, clock())
                    synchronized(this) {
                        if (state.deferredResult == null) {
                            Timber.w("BTN_TEST reply dropped: no request was pending")
                        }
                        state.deferredResult?.complete(button)
                        state = state.copy(deferredResult = null)
                    }
                },
                onFailure = { error ->
                    WatchTrafficLog.recordButton(
                        code = 0x10,
                        label = "Watch button 0x10 parse failed",
                        hex = data,
                        success = false,
                        detail = error.message ?: "Invalid 0x10 frame",
                    )
                    Timber.e("Failed to parse button press: ${error.message}")
                    synchronized(this) {
                        state.deferredResult?.complete(IO.WatchButton.INVALID)
                        state = state.copy(deferredResult = null)
                    }
                },
            )
    }
}
