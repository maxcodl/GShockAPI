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

    data class ActivityHeader(
        val slot: Int,
        val hasGps: Boolean,
        val totalLogSize: Long,
        val startUtc: LocalDateTime?,
        val firstLogAddress: Int,
        val raw: ByteArray,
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
     * Parses a 4 KiB flash block: extracts enabled payload starting at offset 16, and the next block address when
     * present (not 0xFFFFFFFF).
     */
    fun parseBlock(
        block: ByteArray,
        isGpsBlock: Boolean = false,
    ): Pair<ByteArray, Int?> {
        if (block.size <= BLOCK_PAYLOAD_OFFSET) return ByteArray(0) to null
        val sizeOffset = if (isGpsBlock) 2 else 0
        val nextOffset = if (isGpsBlock) 6 else 4
        val len = u16Le(block, sizeOffset).coerceIn(0, (block.size - BLOCK_PAYLOAD_OFFSET).coerceAtLeast(0))
        val payload = block.copyOfRange(BLOCK_PAYLOAD_OFFSET, BLOCK_PAYLOAD_OFFSET + len)
        val next =
            if (block.size >= nextOffset + 4 &&
                !(block[nextOffset] == (-1).toByte() &&
                    block[nextOffset + 1] == (-1).toByte() &&
                    block[nextOffset + 2] == (-1).toByte() &&
                    block[nextOffset + 3] == (-1).toByte())
            ) {
                u32Le(block, nextOffset).toInt()
            } else {
                null
            }
        return payload to next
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
