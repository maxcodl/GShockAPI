package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.LongProcess
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber
import java.io.ByteArrayOutputStream

/**
 * DRSP + Convoy transfer coordinator for G-SQUAD / Move activity and GPS logs (`categories 29..33, 16`).
 * Holds [isActive] while running so [org.avmedia.gshockapi.casio.NotificationSender] holds outgoing phone
 * notification texts until the bulk transfer finishes.
 */
@RequiresApi(Build.VERSION_CODES.O)
object MoveActivityLogIO {
    private const val DRSP_START: Byte = 0x00
    private const val DRSP_END_TRANSACTION: Byte = 0x04
    private const val DRSP_CONFIRM_SECTOR_END: Byte = 0x07
    private const val DRSP_RESTART_SECTOR: Byte = 0x08
    private const val DRSP_CONFIRM_ALL_DATA: Byte = 0x09

    private const val CONVOY_START_STATE: Byte = 0x01
    private const val CONVOY_FAIL_REASON: Byte = 0x03
    private const val CONVOY_CONN_PARAM: Byte = 0x04
    private const val CONVOY_BULK_DATA: Byte = 0x05

    private class Transfer(
        val category: Byte,
        val expectedLength: Int,
        val sectorSize: Int,
    ) {
        val output = ByteArrayOutputStream()
        var sectorBuffer = ByteArrayOutputStream()
        val done = CompletableDeferred<ByteArray?>()
    }

    private val transferMutex = Mutex()
    private val lock = Any()
    private var current: Transfer? = null

    @Volatile var isActive: Boolean = false
        private set

    fun channelOf(hex: String): H5600Channel = H5600WorkoutIO.channelOf(hex)

    /** Reads pending activity/GPS log summaries from a connected Move watch. Returns empty list when unsupported/none. */
    suspend fun requestPending(): List<MoveActivityLogCodec.ActivityRecord> =
        transferMutex.withLock {
            WatchExchange.awaitNoSettingsExchange()
            WatchExchange.awaitSettledAfterTransfer()
            WatchExchange.mutex.withLock {
                isActive = true
                try {
                    val groupBytes =
                        receiveSegment(
                            category = MoveActivityLogCodec.CATEGORY_ACT_LOG_GROUP_HEADER.toByte(),
                            address = MoveActivityLogCodec.ACT_GROUP_HEADER_ADDRESS,
                            length = MoveActivityLogCodec.ACT_GROUP_HEADER_LENGTH,
                            sectorSize = MoveActivityLogCodec.ACT_GROUP_HEADER_LENGTH,
                        ) ?: return@withLock emptyList()

                    val group = MoveActivityLogCodec.parseGroupHeader(groupBytes) ?: return@withLock emptyList()
                    if (group.pendingSlots.isEmpty()) return@withLock emptyList()

                    val out = mutableListOf<MoveActivityLogCodec.ActivityRecord>()
                    for (slot in group.pendingSlots) {
                        val headerBytes =
                            receiveSegment(
                                category = MoveActivityLogCodec.CATEGORY_ACT_LOG_HEADER.toByte(),
                                address = MoveActivityLogCodec.actHeaderAddress(slot),
                                length = MoveActivityLogCodec.ACT_HEADER_LENGTH,
                                sectorSize = MoveActivityLogCodec.ACT_HEADER_LENGTH,
                            ) ?: continue
                        val header = MoveActivityLogCodec.parseActivityHeader(slot, headerBytes) ?: continue
                        val actBytes =
                            if (header.totalLogSize > 0 && header.firstLogAddress > 0) {
                                receiveBlocks(
                                    category = MoveActivityLogCodec.CATEGORY_ACT_LOG_DATA.toByte(),
                                    startAddress = header.firstLogAddress,
                                    expectedTotal = header.totalLogSize,
                                    isGps = false,
                                )
                            } else {
                                ByteArray(0)
                            }
                        val gpsBytes =
                            if (header.hasGps) {
                                val gpsHeaderBytes =
                                    receiveSegment(
                                        category = MoveActivityLogCodec.CATEGORY_GPS_LOG_HEADER.toByte(),
                                        address = MoveActivityLogCodec.gpsHeaderAddress(slot),
                                        length = MoveActivityLogCodec.GPS_HEADER_LENGTH,
                                        sectorSize = MoveActivityLogCodec.LOG_SECTOR_SIZE,
                                    )
                                val gpsHeader = gpsHeaderBytes?.let { MoveActivityLogCodec.parseGpsHeader(slot, it) }
                                if (gpsHeader != null && gpsHeader.totalLogSize > 0 && gpsHeader.firstBlockAddress > 0) {
                                    receiveBlocks(
                                        category = MoveActivityLogCodec.CATEGORY_GPS_LOG_DATA.toByte(),
                                        startAddress = gpsHeader.firstBlockAddress,
                                        expectedTotal = gpsHeader.totalLogSize,
                                        isGps = true,
                                    )
                                } else {
                                    ByteArray(0)
                                }
                            } else {
                                ByteArray(0)
                            }
                        out +=
                            MoveActivityLogCodec.ActivityRecord(
                                slot = slot,
                                startUtc = header.startUtc,
                                hasGps = header.hasGps,
                                activityBytes = actBytes,
                                gpsBytes = gpsBytes,
                            )
                    }
                    out
                } finally {
                    isActive = false
                    WatchExchange.onTransferEnded()
                    synchronized(lock) { current = null }
                }
            }
        }

    private suspend fun receiveBlocks(
        category: Byte,
        startAddress: Int,
        expectedTotal: Long,
        isGps: Boolean,
    ): ByteArray {
        val acc = ByteArrayOutputStream()
        var nextAddr: Int? = startAddress
        var guard = 0
        while (nextAddr != null && acc.size() < expectedTotal && guard++ < 64) {
            val block =
                receiveSegment(
                    category = category,
                    address = nextAddr,
                    length = MoveActivityLogCodec.LOG_BLOCK_SIZE,
                    sectorSize = MoveActivityLogCodec.LOG_SECTOR_SIZE,
                ) ?: break
            val (payload, next) = MoveActivityLogCodec.parseBlock(block, isGps)
            if (payload.isNotEmpty()) acc.write(payload)
            nextAddr = next
        }
        return acc.toByteArray()
    }

    private suspend fun receiveSegment(
        category: Byte,
        address: Int,
        length: Int,
        sectorSize: Int,
    ): ByteArray? {
        val transfer = Transfer(category, length, sectorSize)
        synchronized(lock) { current = transfer }
        // Request standard high-throughput connection interval before DRSP start.
        IO.writeCmd(GetSetMode.CONVOY, byteArrayOf(CONVOY_CONN_PARAM, 0x00, 0x18, 0x00, 0x18, 0x00, 0x00, 0x00, 0x58, 0x02))
        IO.writeCmd(GetSetMode.DATA_REQUEST, MoveActivityLogCodec.startRequest(category.toInt() and 0xFF, address, length))
        val timeout = LongProcess.WORKOUT.answerMs ?: 30_000L
        val res = withTimeoutOrNull(timeout) { transfer.done.await() }
        synchronized(lock) {
            if (current === transfer) current = null
        }
        return res
    }

    fun onDrsp(hex: String) {
        val transfer = synchronized(lock) { current } ?: return
        val bytes = Utils.byteArrayOfIntArray(Utils.toIntArray(hex).toIntArray())
        if (bytes.size < 2) return
        when (bytes[0]) {
            DRSP_START -> {
                Timber.d("MoveActLog: DRSP start cat=${bytes[1].toInt() and 0xFF}")
            }
            0x01.toByte() -> { // sector end confirmation from watch
                val sector = transfer.sectorBuffer.toByteArray()
                transfer.sectorBuffer.reset()
                if (sector.isNotEmpty()) {
                    // Watch sector payload arrives XOR-inverted on Move/H5600 DRSP transfers unless raw; store decoded bytes
                    transfer.output.write(sector)
                    IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_CONFIRM_SECTOR_END, transfer.category, 0x00, 0x00, 0x00, 0x00))
                } else {
                    IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_RESTART_SECTOR, transfer.category, 0x00, 0x00, 0x00, 0x00))
                }
            }
            0x03.toByte() -> { // confirmation all data
                if (transfer.sectorBuffer.size() > 0) {
                    transfer.output.write(transfer.sectorBuffer.toByteArray())
                    transfer.sectorBuffer.reset()
                }
                IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_CONFIRM_ALL_DATA, transfer.category, 0x00, 0x00, 0x00, 0x00))
                IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_END_TRANSACTION, transfer.category, 0x00, 0x00, 0x00, 0x00))
                transfer.done.complete(transfer.output.toByteArray())
            }
            0x02.toByte() -> { // restart sector
                transfer.sectorBuffer.reset()
            }
        }
    }

    fun onConvoy(hex: String) {
        val transfer = synchronized(lock) { current } ?: return
        val bytes = Utils.byteArrayOfIntArray(Utils.toIntArray(hex).toIntArray())
        if (bytes.isEmpty()) return
        when (bytes[0]) {
            CONVOY_BULK_DATA -> {
                if (bytes.size > 1) transfer.sectorBuffer.write(bytes, 1, bytes.size - 1)
            }
            CONVOY_FAIL_REASON -> {
                Timber.w("MoveActLog: transfer failed/aborted by watch")
                IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(0x05, transfer.category, 0x00, 0x00, 0x00, 0x00))
                transfer.done.complete(null)
            }
            CONVOY_START_STATE -> {
                Timber.d("MoveActLog: convoy start state=${bytes.getOrNull(1)}")
            }
        }
    }
}
