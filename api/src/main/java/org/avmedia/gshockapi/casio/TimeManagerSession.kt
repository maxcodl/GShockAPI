package org.avmedia.gshockapi.casio

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A phone-started time update on watches that take the time and home city through the `0x39` time manager.
 * The phone reads `0x39` and acts on the watch's value:
 * - `00` (the watch asks for an update): read `0x28`; if the watch keeps a change made on it, `39 05`; else `39 03`,
 *   then the watch's `39 02`, then the DST, city and time frames.
 * - `02` (the watch is ready): the frames.
 * - `04` (the watch asks whether anything changed): `04` back, then the frames unless the watch keeps a change made on
 *   it. On a GBD-200, `39 07` here, or no answer, left the watch on its G-SHOCK screen; `04` back did not (unconfirmed
 *   for `04` followed by the frames).
 * This code does not send `39 06` (forced update): on a GBD-200 it left the watch on its G-SHOCK screen and its `39 00`
 * came 30-43 s later.
 */
object TimeManagerSession {
    const val CODE = 0x39
    const val WILL_UPDATE = 0x03
    const val CANNOT_UPDATE = 0x05
    const val WATCH_READY = 0x02
    const val NO_CHANGE_ASKED = 0x04

    /** `0x28` frame (code first): byte 8 bit 2 set = the watch keeps a change made on it; the phone must not overwrite it. */
    fun updateAllowed(condition: ByteArray?): Boolean = condition == null || condition.size <= 8 || (condition[8].toInt() and 0x04) == 0

    /** Home city number in a `0x1D` frame (code first): bytes 5-6, little-endian; null if the frame is too short. */
    fun homeCityNo(dstWatchState: ByteArray?): Int? =
        dstWatchState?.takeIf { it.size >= 7 && (it[0].toInt() and 0xFF) == 0x1D }
            ?.let { (it[5].toInt() and 0xFF) or ((it[6].toInt() and 0xFF) shl 8) }

    const val WATCH_ASKS = 0x00
    const val WATCH_ABORTED = 0x05

    @Volatile private var values: Channel<Int>? = null

    /** True while a phone-started update waits for the watch; `0x39` values are then taken here, not by the connection setup. */
    fun isWaiting(): Boolean = values != null

    /** Every `0x39` value from the watch; true when an update in progress took it. */
    fun onWatchValue(value: Int): Boolean {
        val c = values ?: return false
        ConnectionKeepAlive.log("39 %02X during the phone-started time update".format(value))
        c.trySend(value)
        return true
    }

    /** Waits for [wanted]; false on `39 05` (the watch aborted) or after [timeoutMs]. */
    private suspend fun Channel<Int>.awaitValue(
        wanted: Int,
        timeoutMs: Long,
    ): Boolean =
        withTimeoutOrNull(timeoutMs) {
            var v = receive()
            while (v != wanted && v != WATCH_ABORTED) v = receive()
            v == wanted
        } ?: false

    /**
     * Reads `0x39`, runs the exchange the value asks for and then [update]. Returns false (nothing written but the `0x39`
     * values) when the watch keeps its own change, aborts (`39 05`), sends another value, or does not answer within
     * [timeoutMs] at a step.
     */
    suspend fun run(
        requestValue: () -> Unit = { ConnectionKeepAlive.writer.request(CODE) },
        send: (Int) -> Unit = { ConnectionKeepAlive.writer.writeAllFeatures(byteArrayOf(CODE.toByte(), it.toByte())) },
        readCondition: suspend () -> ByteArray? = { org.avmedia.gshockapi.io.RawSettingIO.readFrame(0x28) },
        timeoutMs: Long = 30_000,
        update: suspend () -> Unit,
    ): Boolean {
        val c = Channel<Int>(Channel.UNLIMITED)
        values = c
        try {
            requestValue()
            val first = withTimeoutOrNull(timeoutMs) { c.receive() }
            when (first) {
                WATCH_ASKS -> {
                    if (!updateAllowed(readCondition())) {
                        send(CANNOT_UPDATE)
                        ConnectionKeepAlive.log("time update: the watch keeps its own home city or time, nothing written")
                        return false
                    }
                    send(WILL_UPDATE)
                    if (!c.awaitValue(WATCH_READY, timeoutMs)) {
                        ConnectionKeepAlive.log("time update: no 39 02 from the watch (aborted or timed out), nothing written")
                        return false
                    }
                }
                WATCH_READY -> Unit
                NO_CHANGE_ASKED -> {
                    send(NO_CHANGE_ASKED)
                    if (!updateAllowed(readCondition())) {
                        ConnectionKeepAlive.log("time update: the watch keeps its own home city or time, nothing written")
                        return false
                    }
                }
                else -> {
                    ConnectionKeepAlive.log("time update: 0x39 value ${first ?: "none"}, nothing written")
                    return false
                }
            }
        } finally {
            if (values === c) values = null
            c.close()
        }
        update()
        return true
    }
}
