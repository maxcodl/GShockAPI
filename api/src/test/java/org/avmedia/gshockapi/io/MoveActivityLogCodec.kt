package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import java.time.LocalDateTime
import java.time.ZoneOffset

/**
 * Pure codecs and parsers for activity, lap, and GPS log transfers on G-SQUAD / Move watches.
 */
@RequiresApi(Build.VERSION_CODES.O)
object MoveActivityLogCodec {
    const val CATEGORY_GPS_LOG_DATA: Int = 16
    const val CATEGORY_ACT_LOG_TYPE_CONFIG: Int = 28
    const val CATEGORY_ACT_LOG_GROUP_HEADER: Int = 29
    const val CATEGORY_ACT_LOG_HEADER: Int = 30
    const val CATEGORY_ACT_LOG_DATA: Int = 31
    const val CATEGORY_ACT_LAP_DATA: Int = 32
    const val CATEGORY_GPS_LOG_HEADER: Int = 33

    const val ACT_GROUP_HEADER_ADDRESS: Int = 0x46A000 // 4628480
    const val ACT_GROUP_HEADER_LENGTH: Int = 256
    const val ACT_HEADER_FIRST_ADDRESS: Int = 0x46A100 // 4628736
    const val ACT_HEADER_LENGTH: Int = 256
    const val GPS_HEADER_FIRST_ADDRESS: Int = 0x2000 // 8192
    const val GPS_HEADER_LENGTH: Int = 512
    const val LOG_BLOCK_SIZE: Int = 4096
    const val LOG_SECTOR_SIZE: Int = 512
    const val BLOCK_PAYLOAD_OFFSET: Int = 16
    const val MAX_LOG_SLOTS: Int = 100

    data class GroupHeader(
        val enabledSlots: List<Int>,
        val pendingSlots: List<Int>,
        val finishedSlots: Set<Int>,
        val raw: ByteArray,
    ) {
        fun appTransMask(extraCompleted: Collection<Int> = emptyList()): ByteArray {
            val completed = finishedSlots + extraCompleted
            val mask = ByteArray(13) { 0xFF.toByte() }
            for (slot in 0 until MAX_LOG_SLOTS) {
                if (slot in completed) {
                    val idx = slot / 8
                    mask[idx] = (mask[idx].toInt() and (1 shl (slot % 8)).inv()).toByte()
                }
            }
            return mask
        }
    }

    /**
     * One 256 byte activity header (category 30): byte 0 bit 1 clear = has GPS, 132..135 log size, 140..143 lap
     * size, 149..155 start (UTC, year LE16), 163..166 first log block, 167..170 first lap block (all LE).
     */
    data class ActivityHeader(
        val slot: Int,
        val hasGps: Boolean,
        val totalLogSize: Long,
        val startUtc: LocalDateTime?,
        val firstLogAddress: Int,
        val raw: ByteArray,
        val totalLapSize: Long = 0L,
        val firstLapAddress: Int = 0,
    )

    data class GpsHeader(
        val slot: Int,
        val totalLogSize: Long,
        val firstBlockAddress: Int,
        val raw: ByteArray,
    )

    data class ActivityRecord(
        val slot: Int,
        val startUtc: LocalDateTime?,
        val hasGps: Boolean,
        val activityBytes: ByteArray,
        val gpsBytes: ByteArray,
        val lapBytes: ByteArray = ByteArray(0),
    )

    /** Bit is active (0 in bitmap) within bytes 0..12. */
    fun isSlotEnabled(
        data: ByteArray,
        slot: Int,
    ): Boolean {
        if (slot !in 0 until MAX_LOG_SLOTS) return false
        val idx = slot / 8
        if (data.size <= idx) return false
        return (data[idx].toInt() and (1 shl (slot % 8))) == 0
    }

    /** Bit is marked transferred by the app (0 in bitmap) starting at offset 138. */
    fun isSlotTransferred(
        data: ByteArray,
        slot: Int,
    ): Boolean {
        if (slot !in 0 until MAX_LOG_SLOTS) return false
        val idx = 138 + slot / 8
        if (data.size <= idx) return false
        return (data[idx].toInt() and (1 shl (slot % 8))) == 0
    }

    fun parseGroupHeader(data: ByteArray): GroupHeader? {
        if (data.size < 13) return null
        val enabled = (0 until MAX_LOG_SLOTS).filter { isSlotEnabled(data, it) }
        val finished = (0 until MAX_LOG_SLOTS).filter { isSlotTransferred(data, it) }.toSet()
        val pending = enabled.filter { it !in finished }
        return GroupHeader(enabledSlots = enabled, pendingSlots = pending, finishedSlots = finished, raw = data.copyOf())
    }

    fun actHeaderAddress(slot: Int): Int = ACT_HEADER_FIRST_ADDRESS + slot * ACT_HEADER_LENGTH

    fun gpsHeaderAddress(slot: Int): Int = GPS_HEADER_FIRST_ADDRESS + slot * GPS_HEADER_LENGTH

    fun parseActivityHeader(
        slot: Int,
        data: ByteArray,
    ): ActivityHeader? {
        if (data.size <= 166) return null
        val hasGps = (data[0].toInt() and 0x02) == 0
        val totalSize = u32Le(data, 132)
        val firstAddr = u32Le(data, 163).toInt()
        val startUtc = parseUtcDateTime(data, 149)
        return ActivityHeader(
            slot = slot,
            hasGps = hasGps,
            totalLogSize = totalSize,
            startUtc = startUtc,
            firstLogAddress = firstAddr,
            raw = data.copyOf(),
            totalLapSize = u32Le(data, 140),
            firstLapAddress = if (data.size > 170) u32Le(data, 167).toInt() else 0,
        )
    }

    fun parseGpsHeader(
        slot: Int,
        data: ByteArray,
    ): GpsHeader? {
        if (data.size <= 278) return null
        return GpsHeader(
            slot = slot,
            totalLogSize = u32Le(data, 260),
            firstBlockAddress = u32Le(data, 275).toInt(),
            raw = data.copyOf(),
        )
    }

    /**
     * Parses a 4 KiB flash block. Activity and lap blocks: used size LE16 at byte 1, next block LE32 at byte 6.
     * GPS blocks: used size at byte 0, next block at byte 5. The payload starts at byte 16. There is a next block
     * only when none of its four address bytes is 0xFF.
     */
    fun parseBlock(
        block: ByteArray,
        isGpsBlock: Boolean = false,
    ): Pair<ByteArray, Int?> {
        if (block.size <= BLOCK_PAYLOAD_OFFSET) return ByteArray(0) to null
        val sizeOffset = if (isGpsBlock) 0 else 1
        val nextOffset = if (isGpsBlock) 5 else 6
        val len = u16Le(block, sizeOffset).coerceIn(0, (block.size - BLOCK_PAYLOAD_OFFSET).coerceAtLeast(0))
        val payload = block.copyOfRange(BLOCK_PAYLOAD_OFFSET, BLOCK_PAYLOAD_OFFSET + len)
        val next =
            if (block.size > nextOffset + 3 && (0 until 4).none { block[nextOffset + it] == (-1).toByte() }) {
                u32Le(block, nextOffset).toInt()
            } else {
                null
            }
        return payload to next
    }

    /**
     * The step-count answer (data request category 17) on the bulk channel: every byte inverted; after inverting,
     * bytes 0..1 are the data length (LE) and the answer is that length plus 2 bytes long. It may span several
     * notifications. [feed] returns true once the whole answer is in; [result] gives the inverted-back bytes.
     */
    class StepReplyAssembler {
        private val buffer = java.io.ByteArrayOutputStream()
        private var expected: Int? = null

        fun feed(raw: ByteArray): Boolean {
            val decoded = ByteArray(raw.size) { (raw[it].toInt() xor 0xFF).toByte() }
            if (expected == null) {
                if (decoded.size < 2) return false
                expected = u16Le(decoded, 0) + 2
            }
            buffer.write(decoded)
            return buffer.size() >= (expected ?: Int.MAX_VALUE)
        }

        fun result(): ByteArray {
            val all = buffer.toByteArray()
            return all.copyOf(minOf(all.size, expected ?: all.size))
        }
    }

    /** Today's values from a step-count answer. [steps] 0 when the watch has none yet; [kcal] null when not sent. */
    data class StepReply(
        val timestamp: LocalDateTime?,
        val steps: Int,
        val kcal: Int?,
    )

    /**
     * Parses an inverted-back step-count answer: length(2) year-2000 month day hour minute steps(LE32) kcal(LE16).
     * Steps 0xFFFFFFFE means no data yet; kcal 0xFFFE or more means none. Null when shorter than the steps field.
     */
    fun parseStepReply(d: ByteArray): StepReply? {
        if (d.size < 11) return null
        fun u(i: Int) = d[i].toInt() and 0xFF
        val steps = u(7) or (u(8) shl 8) or (u(9) shl 16) or (u(10) shl 24)
        val timestamp = runCatching { LocalDateTime.of(2000 + u(2), u(3), u(4), u(5), u(6)) }.getOrNull()
        val kcal = if (d.size >= 13) u16Le(d, 11).takeIf { it < 0xFFFE } else null
        return StepReply(timestamp, if (steps == -2) 0 else steps, kcal)
    }

    /** One finished hour of the watch's step history; [startUtc] is the start of that hour in UTC. */
    data class HourSample(val startUtc: LocalDateTime, val steps: Int, val kcal: Int?)

    private const val HISTORY_STEPS = 0x04
    private const val HISTORY_KCAL = 0x05

    /**
     * The hourly history after the 18-byte head of a step answer (byte 17 = 0 when present): blocks of
     * type(1) length(LE16, bytes) then LE16 values. Type 4 = steps, type 5 = kcal (same order). The first value is the
     * hour before the answer's hour (the watch clock is UTC), each next one an hour earlier. 0xFFFE means none (0).
     */
    fun parseHourlyHistory(d: ByteArray): List<HourSample> {
        val reply = parseStepReply(d)?.timestamp ?: return emptyList()
        if (d.size <= 18 || d[17].toInt() != 0) return emptyList()
        val hourStart = reply.withMinute(0)
        val steps = ArrayList<Int>()
        val kcal = ArrayList<Int>()
        var i = 18
        while (i + 3 <= d.size) {
            val type = d[i].toInt() and 0xFF
            val length = u16Le(d, i + 1)
            i += 3
            val end = minOf(d.size, i + length)
            while (i + 2 <= end) {
                val value = u16Le(d, i).let { if (it >= 0xFFFE) 0 else it }
                when (type) {
                    HISTORY_STEPS -> steps += value
                    HISTORY_KCAL -> kcal += value
                }
                i += 2
            }
            i = end
        }
        return steps.mapIndexed { n, s -> HourSample(hourStart.minusHours(n + 1L), s, kcal.getOrNull(n)) }
    }

    /** DRSP start packet: `[0x00, category, addr LE32, length LE32]`. */
    fun startRequest(
        category: Int,
        address: Int,
        length: Int,
    ): ByteArray =
        byteArrayOf(
            0x00,
            category.toByte(),
            (address and 0xFF).toByte(),
            ((address ushr 8) and 0xFF).toByte(),
            ((address ushr 16) and 0xFF).toByte(),
            ((address ushr 24) and 0xFF).toByte(),
            (length and 0xFF).toByte(),
            ((length ushr 8) and 0xFF).toByte(),
            ((length ushr 16) and 0xFF).toByte(),
            ((length ushr 24) and 0xFF).toByte(),
        )

    private fun parseUtcDateTime(
        data: ByteArray,
        offset: Int,
    ): LocalDateTime? {
        if (data.size <= offset + 6) return null
        val year = u16Le(data, offset)
        val month = data[offset + 2].toInt() and 0xFF
        val day = data[offset + 3].toInt() and 0xFF
        val hour = data[offset + 4].toInt() and 0xFF
        val minute = data[offset + 5].toInt() and 0xFF
        val second = data[offset + 6].toInt() and 0xFF
        return runCatching { LocalDateTime.of(year, month, day, hour, minute, second).atOffset(ZoneOffset.UTC).toLocalDateTime() }.getOrNull()
    }

    private fun u16Le(
        b: ByteArray,
        i: Int,
    ): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun u32Le(
        b: ByteArray,
        i: Int,
    ): Long =
        ((b[i].toInt() and 0xFF).toLong()) or
            (((b[i + 1].toInt() and 0xFF).toLong()) shl 8) or
            (((b[i + 2].toInt() and 0xFF).toLong()) shl 16) or
            (((b[i + 3].toInt() and 0xFF).toLong()) shl 24)
}
