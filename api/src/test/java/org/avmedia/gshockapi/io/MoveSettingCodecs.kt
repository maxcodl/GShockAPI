package org.avmedia.gshockapi.io

import kotlin.math.roundToInt

/**
 * Pure codecs for Move / G-SQUAD BLE alerts (`0x11`), run-mode assisted GPS location (`0x48`), and
 * synchronous buzzer stop (`0x4C`).
 *
 * Frame layout always starts with the command byte at index `0`, so value byte `bArr[i]` corresponds
 * to frame index `i + 1`.
 */
object MoveSettingCodecs {
    const val BLE_CODE: Int = 0x11
    const val RUN_LOCATION_CODE: Int = 0x48
    const val SYNCHRONOUS_BUZZER_CODE: Int = 0x4C
    private const val BLE_MIN_VALUE_INDEX: Int = 9

    data class BleAlertFlags(
        val call: Int,
        val mail: Int,
        val sns: Int,
        val vibration: Int,
    )

    data class BleConnectionSettings(
        val autoReconnectEnabled: Boolean,
        val reconnectHour: Int,
        val reconnectMinute: Int,
        val connectingPeriod: Int,
        val highPerformanceMode: Boolean,
    )

    private const val BLE_CONN_MIN_VALUE_INDEX: Int = 13

    /**
     * Parses classic/Move `0x11` alert flags from a full frame (byte 0 = `0x11`, value len >= 10).
     */
    fun parseBleAlertFlags(frame: ByteArray): BleAlertFlags? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX)) return null
        val b0 = Frame.u8(frame, 0) ?: return null
        val b2 = Frame.u8(frame, 2) ?: return null
        val b3 = Frame.u8(frame, 3) ?: return null
        return BleAlertFlags(
            call = ((b0 ushr 6) and 0x03),
            mail = ((b0 ushr 2) and 0x03),
            sns = ((b2 ushr 4) and 0x03),
            vibration = (b3 and 0x0F),
        )
    }

    /** Parses `0x11` auto-reconnect schedule, connecting period, and high-performance interval fields. */
    fun parseBleConnectionSettings(frame: ByteArray): BleConnectionSettings? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_CONN_MIN_VALUE_INDEX)) return null
        val b5 = Frame.u8(frame, 5) ?: return null
        val b6 = Frame.u8(frame, 6) ?: return null
        val b7 = Frame.u8(frame, 7) ?: return null
        val b8 = Frame.u8(frame, 8) ?: return null
        val b11 = Frame.u8(frame, 11) ?: return null
        val b12 = Frame.u8(frame, 12) ?: return null
        val b13 = Frame.u8(frame, 13) ?: return null
        val intervalMs = (((b5 and 0xFF) or ((b6 and 0xFF) shl 8)) * 1.25f).roundToInt()
        val latency = ((b8 and 0xFF) shl 8) or (b7 and 0xFF)
        return BleConnectionSettings(
            autoReconnectEnabled = (b11 and 0x80) == 0,
            reconnectHour = (b11 and 0x7F).coerceIn(0, 23),
            reconnectMinute = b12.coerceIn(0, 59),
            connectingPeriod = b13 and 0xFF,
            highPerformanceMode = (intervalMs == 300 && latency == 1),
        )
    }

    fun withBleAutoReconnectEnabled(
        frame: ByteArray,
        enabled: Boolean,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, 11)) return null
        val b11 = Frame.u8(frame, 11) ?: return null
        val next = if (enabled) (b11 and 0x7F) else (b11 or 0x80)
        return Frame.withBytes(frame, mapOf(11 to next))
    }

    fun withBleAutoReconnectTime(
        frame: ByteArray,
        hour: Int,
        minute: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, 12) || hour !in 0..23 || minute !in 0..59) return null
        val b11 = Frame.u8(frame, 11) ?: return null
        val nextHour = (b11 and 0x80) or (hour and 0x7F)
        return Frame.withBytes(frame, mapOf(11 to nextHour, 12 to (minute and 0xFF)))
    }

    fun withBleConnectingPeriod(
        frame: ByteArray,
        period: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, 13) || period !in 0..255) return null
        return Frame.withBytes(frame, mapOf(13 to period))
    }

    fun withBleHighPerformanceMode(
        frame: ByteArray,
        highPerformance: Boolean,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, 8)) return null
        val ticks = (300f / 1.25f).roundToInt()
        val latency = if (highPerformance) 1 else 4
        return Frame.withBytes(
            frame,
            mapOf(
                5 to (ticks and 0xFF),
                6 to ((ticks ushr 8) and 0xFF),
                7 to latency,
                8 to 0,
            ),
        )
    }

    /** Updates incoming call alert level (`0..3`) in a `0x11` frame. */
    fun withBleCallAlert(
        frame: ByteArray,
        level: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || level !in 0..3) return null
        val b0 = Frame.u8(frame, 0) ?: return null
        val next = (b0 and 0x3F) or ((level and 0x03) shl 6)
        return Frame.withBytes(frame, mapOf(0 to next))
    }

    /** Updates mail alert level (`0..3`) in a `0x11` frame. */
    fun withBleMailAlert(
        frame: ByteArray,
        level: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || level !in 0..3) return null
        val b0 = Frame.u8(frame, 0) ?: return null
        val next = (b0 and 0xF3) or ((level and 0x03) shl 2)
        return Frame.withBytes(frame, mapOf(0 to next))
    }

    /** Updates SNS alert level (`0..3`) in a `0x11` frame. */
    fun withBleSnsAlert(
        frame: ByteArray,
        level: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || level !in 0..3) return null
        val b2 = Frame.u8(frame, 2) ?: return null
        val next = (b2 and 0xCF) or ((level and 0x03) shl 4)
        return Frame.withBytes(frame, mapOf(2 to next))
    }

    /** Updates BLE alert vibration (`0..15`) in a `0x11` frame. */
    fun withBleAlertVibration(
        frame: ByteArray,
        value: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || value !in 0..15) return null
        val b3 = Frame.u8(frame, 3) ?: return null
        val next = (b3 and 0xF0) or (value and 0x0F)
        return Frame.withBytes(frame, mapOf(3 to next))
    }

    /** Phone → watch `0x48` commands: GPS ready, GPS not available, running distance. */
    const val RUN_LOCATION_GPS_READY: Int = 3
    const val RUN_LOCATION_NO_GPS: Int = 4
    const val RUN_LOCATION_DISTANCE: Int = 5

    /** `0x48` running-distance packet: command 5, distance in metres (16-bit). */
    fun encodeRunDistance(meters: Int): ByteArray =
        encodeRunModeLocation(RUN_LOCATION_DISTANCE, meters.coerceIn(0, 0xFFFF))

    /** Encodes a `0x48` LocationServiceForRunMode packet (`command`, 16-bit parameter [value]). */
    fun encodeRunModeLocation(
        command: Int,
        value: Int,
    ): ByteArray =
        byteArrayOf(
            RUN_LOCATION_CODE.toByte(),
            command.toByte(),
            0x00,
            0xC8.toByte(),
            0x00,
            20,
            10,
            (value and 0xFF).toByte(),
            ((value ushr 8) and 0xFF).toByte(),
            0x34,
            1,
            0x40,
            1,
            1,
            0,
            0xDC.toByte(),
            5,
        )

    /** Encodes `0x4C` SynchronousBuzzer start command `[0x4C, 0x00, type]`. */
    fun encodeSynchronousBuzzerStart(type: Int): ByteArray =
        byteArrayOf(SYNCHRONOUS_BUZZER_CODE.toByte(), 0x00, type.toByte())

    /** Encodes `0x4C` SynchronousBuzzer stop command `[0x4C, 0x02, type]`. */
    fun encodeSynchronousBuzzerStop(type: Int): ByteArray =
        byteArrayOf(SYNCHRONOUS_BUZZER_CODE.toByte(), 0x02, type.toByte())

    /** Extracts buzzer type byte from a full `0x4C` frame (frame index `2`, value index `1`). */
    fun parseSynchronousBuzzerType(frame: ByteArray): Int? {
        if (!Frame.hasIndex(frame, SYNCHRONOUS_BUZZER_CODE, 1)) return null
        return Frame.u8(frame, 1)
    }

    /**
     * More `0x11` alert fields (value indices): index 0 bits 0-1 other apps level (0..3), index 1 bits 6-7 calendar
     * level (0..3), index 3 bits 4-7 alarm alert code (valid codes 2, 5, 10; what they mean on the watch is not
     * known), index 4 bit 6 clear = alert animation on.
     */
    data class BleExtraAlerts(
        val others: Int,
        val calendar: Int,
        val alarm: Int,
        val animation: Boolean,
    )

    val BLE_ALARM_CODES: Set<Int> = setOf(2, 5, 10)

    fun parseBleExtraAlerts(frame: ByteArray): BleExtraAlerts? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX)) return null
        val b0 = Frame.u8(frame, 0) ?: return null
        val b1 = Frame.u8(frame, 1) ?: return null
        val b3 = Frame.u8(frame, 3) ?: return null
        val b4 = Frame.u8(frame, 4) ?: return null
        return BleExtraAlerts(
            others = b0 and 0x03,
            calendar = (b1 ushr 6) and 0x03,
            alarm = (b3 ushr 4) and 0x0F,
            animation = (b4 and 0x40) == 0,
        )
    }

    /** Updates the other apps alert level (`0..3`), value index 0 bits 0-1. */
    fun withBleOthersAlert(
        frame: ByteArray,
        level: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || level !in 0..3) return null
        val b0 = Frame.u8(frame, 0) ?: return null
        return Frame.withBytes(frame, mapOf(0 to ((b0 and 0xFC) or level)))
    }

    /** Updates the calendar alert level (`0..3`), value index 1 bits 6-7. */
    fun withBleCalendarAlert(
        frame: ByteArray,
        level: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || level !in 0..3) return null
        val b1 = Frame.u8(frame, 1) ?: return null
        return Frame.withBytes(frame, mapOf(1 to ((b1 and 0x3F) or (level shl 6))))
    }

    /** Updates the alarm alert code (one of [BLE_ALARM_CODES]), value index 3 bits 4-7; the vibration nibble is kept. */
    fun withBleAlarmAlert(
        frame: ByteArray,
        code: Int,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX) || code !in BLE_ALARM_CODES) return null
        val b3 = Frame.u8(frame, 3) ?: return null
        return Frame.withBytes(frame, mapOf(3 to ((b3 and 0x0F) or (code shl 4))))
    }

    /** Turns the alert animation on or off: value index 4 bit 6, clear means on. */
    fun withBleAlertAnimation(
        frame: ByteArray,
        on: Boolean,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, BLE_MIN_VALUE_INDEX)) return null
        val b4 = Frame.u8(frame, 4) ?: return null
        return Frame.withBytes(frame, mapOf(4 to Frame.bits(b4, 0x40, !on)))
    }

    /** Availability confirmation switch: value index 10 bit 6 set means on. Null when the frame is too short. */
    fun parseBleAvailabilityConfirmation(frame: ByteArray): Boolean? {
        if (!Frame.hasIndex(frame, BLE_CODE, 10)) return null
        val b10 = Frame.u8(frame, 10) ?: return null
        return (b10 and 0x40) != 0
    }

    fun withBleAvailabilityConfirmation(
        frame: ByteArray,
        on: Boolean,
    ): ByteArray? {
        if (!Frame.hasIndex(frame, BLE_CODE, 10)) return null
        val b10 = Frame.u8(frame, 10) ?: return null
        return Frame.withBytes(frame, mapOf(10 to Frame.bits(b10, 0x40, on)))
    }

    // ---- Workout / interval timer names (0x44 + index) ----

    const val TIMER_NAME_CODE: Int = 0x44

    /** The only timer indices the watch answers properly; 0 and 6+ return garbage, so they are never sent. */
    val TIMER_NAME_INDICES: IntRange = 1..5

    /** Name bytes after `44 <index>` in the 20-byte frame. */
    const val TIMER_NAME_FIELD_LEN: Int = 18

    /** The longest name the watch shows. */
    const val TIMER_NAME_MAX_LEN: Int = 14

    /** Read request `44 <index>`; null for an index outside [TIMER_NAME_INDICES]. */
    fun timerNameRequest(index: Int): ByteArray? =
        if (index in TIMER_NAME_INDICES) byteArrayOf(TIMER_NAME_CODE.toByte(), index.toByte()) else null

    /** The name in a `44 <index> <18 bytes, zero padded>` frame, or null when the frame is not for [index]. */
    fun parseTimerName(frame: ByteArray, index: Int): String? {
        if (index !in TIMER_NAME_INDICES || frame.size < 3) return null
        if ((frame[0].toInt() and 0xFF) != TIMER_NAME_CODE || (frame[1].toInt() and 0xFF) != index) return null
        val bytes = frame.copyOfRange(2, minOf(frame.size, 2 + TIMER_NAME_FIELD_LEN))
        val end = bytes.indexOf(0).let { if (it < 0) bytes.size else it }
        return String(bytes, 0, end, Charsets.US_ASCII)
    }

    /** Characters the watch takes besides A-Z and 0-9 (no lower case, no space: a space becomes _). */
    const val TIMER_NAME_SYMBOLS: String = "/+-_!?&"

    /** Upper case, space as _, only A-Z 0-9 and [TIMER_NAME_SYMBOLS], at most [TIMER_NAME_MAX_LEN] characters. */
    fun cleanTimerName(name: String): String =
        name.uppercase().replace(' ', '_').filter { it in 'A'..'Z' || it in '0'..'9' || it in TIMER_NAME_SYMBOLS }.take(TIMER_NAME_MAX_LEN)

    /** Write frame `44 <index> <name, zero padded to 18>`; null for a bad index or a name that cleans to empty. */
    fun encodeTimerName(index: Int, name: String): ByteArray? {
        if (index !in TIMER_NAME_INDICES) return null
        val clean = cleanTimerName(name).trim()
        if (clean.isEmpty()) return null
        val out = ByteArray(2 + TIMER_NAME_FIELD_LEN)
        out[0] = TIMER_NAME_CODE.toByte()
        out[1] = index.toByte()
        clean.toByteArray(Charsets.US_ASCII).copyInto(out, 2)
        return out
    }

    // ---- Run mode face (0x3E): 9 data-field slots ----

    const val RUN_FACE_CODE: Int = 0x3E
    const val RUN_FACE_SLOTS: Int = 9

    /** Field numbers seen on the watch (0..9); anything else is not written. */
    val RUN_FACE_VALUES: IntRange = 0..9

    /**
     * What each field value shows on the GBD-200 run screens, read off the watch's own pages. 6 and 8 were not seen on the
     * watch yet: their names are a guess (unverified) and carry a question mark.
     */
    val RUN_FACE_FIELD_NAMES: Map<Int, String> = mapOf(
        0 to "Split time",
        1 to "Distance",
        2 to "Pace",
        3 to "Lap time",
        4 to "Lap distance",
        5 to "Lap pace",
        6 to "6 (Avg. pace?)",
        7 to "Speed",
        8 to "8 (Avg. speed?)",
        9 to "Calories",
    )

    /** Field values whose name is not confirmed on the watch yet. */
    val RUN_FACE_UNVERIFIED: Set<Int> = setOf(6, 8)

    /** The name of field [value], or "Field N" for a value outside the known list. */
    fun runFaceFieldName(value: Int): String = RUN_FACE_FIELD_NAMES[value] ?: "Field $value"

    /** The 9 slot bytes of a `3E` frame, or null when it is too short. */
    fun parseRunFace(frame: ByteArray): List<Int>? {
        if (frame.size < 1 + RUN_FACE_SLOTS || (frame[0].toInt() and 0xFF) != RUN_FACE_CODE) return null
        return (1..RUN_FACE_SLOTS).map { frame[it].toInt() and 0xFF }
    }

    /** Sets slot [slot] (0-based) to [value]; null for a bad slot, a value outside [RUN_FACE_VALUES] or a short frame. */
    fun withRunFaceSlot(frame: ByteArray, slot: Int, value: Int): ByteArray? {
        if (parseRunFace(frame) == null || slot !in 0 until RUN_FACE_SLOTS || value !in RUN_FACE_VALUES) return null
        return frame.copyOf().also { it[1 + slot] = value.toByte() }
    }

    // ---- Find watch (0x01 immediate alert) ----

    const val IMMEDIATE_ALERT_CODE: Int = 0x01

    /** `01 02` makes the watch ring, `01 00` stops it. */
    fun encodeFindWatch(ring: Boolean): ByteArray =
        byteArrayOf(IMMEDIATE_ALERT_CODE.toByte(), if (ring) 0x02 else 0x00)

    // ---- Version information (0x20) ----

    const val VERSION_CODE: Int = 0x20

    /** Fields of the `0x20` answer, named as the watch's own version screen names them. */
    data class WatchVersion(
        val dstRule: Int,
        val dstId: Int,
        val moduleFactory: Int,
        val moduleRom: Int,
        val bleVersion: Int,
    ) {
        /** Label, the watch screen's own name, and the value in hex, in frame order (bytes 1, 2, 4, 12, 13). */
        fun labelled(): List<Triple<String, String, String>> = listOf(
            Triple("DST rule", "DSTRULE", dstRule),
            Triple("DST ID", "DSTID", dstId),
            Triple("Factory version", "M 1FACT", moduleFactory),
            Triple("Watch ROM / BLE ID", "M 1ROM / ID", moduleRom),
            Triple("BLE firmware version", "VER", bleVersion),
        ).map { (label, watch, v) -> Triple(label, watch, "%02X".format(v)) }
    }

    /** Frame bytes 1, 2, 4, 12, 13; null when the frame is too short. */
    fun parseWatchVersion(frame: ByteArray): WatchVersion? {
        if (frame.size < 14 || (frame[0].toInt() and 0xFF) != VERSION_CODE) return null
        fun u(i: Int) = frame[i].toInt() and 0xFF
        return WatchVersion(dstRule = u(1), dstId = u(2), moduleFactory = u(4), moduleRom = u(12), bleVersion = u(13))
    }

    val BLE_FLAG_BYTE_2: Set<Int> = setOf(2)
    val BLE_FLAG_BYTE_5: Set<Int> = setOf(5)
    val BLE_FLAG_BYTE_11: Set<Int> = setOf(11)

    val BLE_FLAG_BYTE_1: Set<Int> = setOf(1)
    val BLE_FLAG_BYTE_3: Set<Int> = setOf(3)
    val BLE_FLAG_BYTE_4: Set<Int> = setOf(4)
    val BLE_PERF_BYTES: Set<Int> = setOf(6, 7, 8, 9)
    val BLE_RECONNECT_BYTES: Set<Int> = setOf(12, 13)
    val BLE_CONNECT_PERIOD_BYTES: Set<Int> = setOf(14)

    // ---- Goals (0x43, GBD-200): the step goal is StepGoalCodec's; the other goals follow it ----

    const val GOALS_CODE: Int = 0x43

    /**
     * The goals after the step goal, as the watch stores them (frame bytes, low byte first): daily kcal 4-5, monthly
     * distance 6-7 (units of 100 m), monthly time 9-10 (minutes), daily distance 11-12 (units of 5 m). The watch answers
     * 0 for daily kcal and daily distance: those are only ever written.
     */
    data class Goals(val dailyKcal: Int, val monthlyDistanceM: Int, val monthlyMinutes: Int, val dailyDistanceM: Int)

    val GOALS_BYTES: Set<Int> = setOf(4, 5, 6, 7, 9, 10, 11, 12)

    /** The goals bytes the watch answers 0 for (daily kcal, daily distance). */
    val GOALS_WRITE_ONLY_BYTES: Set<Int> = setOf(4, 5, 11, 12)

    private fun le16(frame: ByteArray, i: Int) = (frame[i].toInt() and 0xFF) or ((frame[i + 1].toInt() and 0xFF) shl 8)

    fun parseGoals(frame: ByteArray): Goals? {
        if (frame.size < 13 || (frame[0].toInt() and 0xFF) != GOALS_CODE) return null
        return Goals(
            dailyKcal = le16(frame, 4),
            monthlyDistanceM = le16(frame, 6) * 100,
            monthlyMinutes = le16(frame, 9),
            dailyDistanceM = le16(frame, 11) * 5,
        )
    }

    /** [frame] with [goals] in it (values clamped to what the fields hold); null when the frame is not a goals frame. */
    fun withGoals(frame: ByteArray, goals: Goals): ByteArray? {
        if (parseGoals(frame) == null) return null
        val out = frame.copyOf()
        fun put(i: Int, v: Int) {
            val c = v.coerceIn(0, 0xFFFF)
            out[i] = (c and 0xFF).toByte()
            out[i + 1] = ((c shr 8) and 0xFF).toByte()
        }
        put(4, goals.dailyKcal)
        put(6, goals.monthlyDistanceM / 100)
        put(9, goals.monthlyMinutes)
        put(11, goals.dailyDistanceM / 5)
        return out
    }

    // ---- Interval timer (0x2A, GBD-200): repeat count + 5 steps, named by 0x44 ----

    const val INTERVAL_TIMER_CODE: Int = 0x2A
    const val INTERVAL_STEPS: Int = 5
    val INTERVAL_REPEAT: IntRange = 1..20

    /** Longest step: 60 minutes. A step of 0 is skipped by the watch. */
    const val INTERVAL_STEP_MAX_SEC: Int = 3600

    /** [repeat] rounds of [stepSeconds] (5 values, 0 = skipped step). */
    data class IntervalTimer(val repeat: Int, val stepSeconds: List<Int>)

    val INTERVAL_TIMER_BYTES: Set<Int> = (1..16).toSet()

    private fun fromBcd(b: Byte): Int = ((b.toInt() shr 4) and 0x0F) * 10 + (b.toInt() and 0x0F)

    private fun toBcd(v: Int): Byte = (((v / 10) shl 4) or (v % 10)).toByte()

    /** `2A <repeat, binary> 5 × (seconds BCD, minutes BCD, 00)`. */
    fun parseIntervalTimer(frame: ByteArray): IntervalTimer? {
        if (frame.size < 2 + INTERVAL_STEPS * 3 || (frame[0].toInt() and 0xFF) != INTERVAL_TIMER_CODE) return null
        val steps = (0 until INTERVAL_STEPS).map { i -> fromBcd(frame[3 + i * 3]) * 60 + fromBcd(frame[2 + i * 3]) }
        return IntervalTimer(frame[1].toInt() and 0xFF, steps)
    }

    fun encodeIntervalTimer(timer: IntervalTimer): ByteArray? {
        if (timer.repeat !in INTERVAL_REPEAT || timer.stepSeconds.size != INTERVAL_STEPS) return null
        if (timer.stepSeconds.any { it !in 0..INTERVAL_STEP_MAX_SEC }) return null
        val out = ByteArray(2 + INTERVAL_STEPS * 3)
        out[0] = INTERVAL_TIMER_CODE.toByte()
        out[1] = timer.repeat.toByte()
        timer.stepSeconds.forEachIndexed { i, s ->
            out[2 + i * 3] = toBcd(s % 60)
            out[3 + i * 3] = toBcd(s / 60)
        }
        return out
    }

    // ---- Rewrite step counts (0x4D, write only) ----

    const val REWRITE_STEPS_CODE: Int = 0x4D
    const val REWRITE_STEPS_DAYS: Int = 8
    const val REWRITE_STEPS_MAX: Int = 99_999

    /**
     * The step counts of today and the 7 days before ([steps], today first, missing days 0), as the watch takes them:
     * two frames `4D 00 <days 0-3>` and `4D 01 <days 4-7>`, each day 4 bytes low byte first, clamped to 0..99 999.
     * This replaces the watch's own counts (its 7-day screen and today's total).
     */
    fun encodeRewriteSteps(steps: List<Int>): List<ByteArray> {
        val data = ByteArray(REWRITE_STEPS_DAYS * 4)
        steps.take(REWRITE_STEPS_DAYS).forEachIndexed { i, s ->
            val v = s.coerceIn(0, REWRITE_STEPS_MAX)
            for (b in 0..3) data[i * 4 + b] = ((v ushr (8 * b)) and 0xFF).toByte()
        }
        return (0..1).map { unit ->
            byteArrayOf(REWRITE_STEPS_CODE.toByte(), unit.toByte()) + data.copyOfRange(unit * 16, unit * 16 + 16)
        }
    }
}
