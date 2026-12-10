package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import org.avmedia.gshockapi.ble.Connection
import org.avmedia.gshockapi.ble.GetSetMode
import org.json.JSONArray
import org.json.JSONObject

/**
 * Pure functional core and IO wrapper for Watch Hand Alignment / Hand Set (`0x1A` `CASIO_SETTING_FOR_HAND_SET`).
 *
 * Frame layout: `[0x1A, paramBytesLen, {(cmd & 0x0F) | ((motor << 4) & 0xF0), countLo, countMid, countHi}, ...]`
 * Up to 4 hand-set commands can be batched in a single write (16 command parameter bytes max).
 */
object HandSetIOFunctional {
    const val OPCODE: Int = 0x1A
    const val MAX_COMMANDS: Int = 4

    data class HandSetCommand(
        val commandId: Int,
        val motor: Int,
        val counter: Int,
    )

    fun encodeCommands(commands: List<HandSetCommand>): ByteArray {
        require(commands.isNotEmpty() && commands.size <= MAX_COMMANDS) {
            "HandSet commands count must be in 1..$MAX_COMMANDS"
        }
        val paramLen = commands.size * 4
        val frame = ByteArray(1 + 1 + paramLen)
        frame[0] = OPCODE.toByte()
        frame[1] = paramLen.toByte()
        var idx = 2
        for (cmd in commands) {
            frame[idx] = ((cmd.commandId and 0x0F) or ((cmd.motor shl 4) and 0xF0)).toByte()
            frame[idx + 1] = (cmd.counter and 0xFF).toByte()
            frame[idx + 2] = ((cmd.counter ushr 8) and 0xFF).toByte()
            frame[idx + 3] = ((cmd.counter ushr 16) and 0xFF).toByte()
            idx += 4
        }
        return frame
    }

    /** Encodes a single-motor reset-to-origin command (commandId=0, motor=[motor], counter=0). */
    fun encodeReset(motor: Int = 0): ByteArray = encodeCommands(listOf(HandSetCommand(commandId = 0, motor = motor, counter = 0)))

    /** Encodes legacy dial-reset sequence (`0x21`) for older models without `0x1A`. */
    fun encodeLegacyReset(): ByteArray = byteArrayOf(0x21)
}

@RequiresApi(Build.VERSION_CODES.O)
object HandSetIO {
    /** Reads the current hand-set register (`0x1A`). */
    suspend fun read(): ByteArray? = RawSettingIO.read(byteArrayOf(HandSetIOFunctional.OPCODE.toByte())).frame

    /** Sends one or more hand-set adjustment commands (`0x1A`) to the watch. */
    suspend fun write(commands: List<HandSetIOFunctional.HandSetCommand>): Boolean =
        IO.writeChecked(GetSetMode.SET, HandSetIOFunctional.encodeCommands(commands))

    /** Handles `RESET_HAND` message dispatch (`{"action":"RESET_HAND","value":...}`). */
    fun sendToWatch(message: String) {
        val valueObj = runCatching { JSONObject(message).opt("value") }.getOrNull()
        val payload =
            when (valueObj) {
                is JSONArray -> {
                    val list =
                        (0 until valueObj.length().coerceAtMost(HandSetIOFunctional.MAX_COMMANDS)).mapNotNull { i ->
                            val o = valueObj.optJSONObject(i) ?: return@mapNotNull null
                            HandSetIOFunctional.HandSetCommand(
                                commandId = o.optInt("commandId", 0),
                                motor = o.optInt("motor", 0),
                                counter = o.optInt("counter", 0),
                            )
                        }
                    if (list.isEmpty()) HandSetIOFunctional.encodeReset() else HandSetIOFunctional.encodeCommands(list)
                }
                is JSONObject -> {
                    val motor = valueObj.optInt("motor", 0)
                    val cmd = valueObj.optInt("commandId", 0)
                    val counter = valueObj.optInt("counter", 0)
                    HandSetIOFunctional.encodeCommands(listOf(HandSetIOFunctional.HandSetCommand(cmd, motor, counter)))
                }
                else -> {
                    if (Connection.serviceFound(GetSetMode.SET) != false) {
                        HandSetIOFunctional.encodeReset()
                    } else {
                        HandSetIOFunctional.encodeLegacyReset()
                    }
                }
            }
        IO.writeCmd(GetSetMode.SET, payload)
    }
}
