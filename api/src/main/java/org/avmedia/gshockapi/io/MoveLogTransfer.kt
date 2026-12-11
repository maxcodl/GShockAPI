package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** What one Move log read did. [error] null = finished (also with nothing to read). */
class MoveLogRunResult(val records: List<MoveActivityLogCodec.ActivityRecord>, val error: String?)

/**
 * Reads the activity logs of a Move watch (GBD-200 family) over a [WorkoutLink]. The caller holds the exchange lock.
 *
 * Session and reads use the same frames as the workout transfer:
 * - start: data request `00 1C` (10 bytes), bulk start state `00 00 00`; the watch answers kind `00` (state, reason)
 *   and echoes the request; then the bulk connection parameters (kind `04`) and transfer sizes (kind `06`).
 * - read: data request `00 cat address(LE32) length(LE32)`; bulk kind `05` frames carry chunks of 256 (headers) or
 *   512 (blocks) data bytes plus a CRC-16 (low byte first), the data inverted; the watch's `07` (sector end) and `09`
 *   (all sent) are answered with the frame itself, `04 cat` ends a read.
 * - end: connection parameters back, then `04 1C` (`03 1C` on an abort).
 *
 * Layout: group header category 29 at 0x46A000 (256 bytes), activity headers category 30 at 0x46A100 + 256 * slot,
 * activity blocks category 31 and lap blocks category 32 (4096 bytes each, chained), see [MoveActivityLogCodec].
 *
 * Read only: no fetched mark is written, so the logs stay new on the watch. GPS blocks (a separate session) are not read.
 */
@RequiresApi(Build.VERSION_CODES.O)
class MoveLogTransfer(
    private val link: WorkoutLink,
    private val inbox: Channel<WorkoutMsg>,
    private val replyTimeoutMs: Long = org.avmedia.gshockapi.casio.LongProcess.WORKOUT.answerMs!!,
    private val sessionTimeoutMs: Long = org.avmedia.gshockapi.casio.LongProcess.WORKOUT.totalMs!!,
    private val readTimeoutMs: Long = 10_000L,
    private val blockGapMs: Long = BLOCK_GAP_MS,
    private val log: (String) -> Unit = {},
) {
    private class Fail(val text: String) : Exception(text)

    private var sessionOpen = false
    private var paramsSent = false

    suspend fun run(): MoveLogRunResult {
        val out = mutableListOf<MoveActivityLogCodec.ActivityRecord>()
        try {
            start()
            val groupBytes =
                read(CAT_GROUP, MoveActivityLogCodec.ACT_GROUP_HEADER_ADDRESS.toLong(), MoveActivityLogCodec.ACT_GROUP_HEADER_LENGTH, HEADER_CHUNK)
                    ?: throw Fail("the log list could not be read")
            val group = MoveActivityLogCodec.parseGroupHeader(groupBytes) ?: throw Fail("the log list is too short")
            log("Move logs: ${group.enabledSlots.size} on the watch, ${group.pendingSlots.size} new (slots ${group.pendingSlots})")
            val headers =
                group.pendingSlots.mapNotNull { slot ->
                    val bytes =
                        read(CAT_HEADER, MoveActivityLogCodec.actHeaderAddress(slot).toLong(), MoveActivityLogCodec.ACT_HEADER_LENGTH, HEADER_CHUNK)
                            ?: throw Fail("the header of log ${slot + 1} could not be read")
                    MoveActivityLogCodec.parseActivityHeader(slot, bytes)
                }
            for (h in headers.sortedBy { it.startUtc }) {
                val act = chain(CAT_DATA, h.firstLogAddress, h.totalLogSize) ?: throw Fail("log ${h.slot + 1}: data blocks could not be read")
                val laps = chain(CAT_LAPS, h.firstLapAddress, h.totalLapSize) ?: throw Fail("log ${h.slot + 1}: lap blocks could not be read")
                log("Move logs: slot ${h.slot} ${act.size} data bytes, ${laps.size} lap bytes")
                out +=
                    MoveActivityLogCodec.ActivityRecord(
                        slot = h.slot,
                        startUtc = h.startUtc,
                        hasGps = h.hasGps,
                        activityBytes = act,
                        gpsBytes = ByteArray(0),
                        lapBytes = laps,
                    )
            }
            finish(abort = false)
            return MoveLogRunResult(out, null)
        } catch (f: Fail) {
            finish(abort = true)
            return MoveLogRunResult(out, f.text)
        } finally {
            if (sessionOpen) close(abort = true)
        }
    }

    private suspend fun start() {
        val open = request(CAT_SESSION, 0L, 0)
        var echoed = false
        sessionOpen = true
        drsp(open)
        val ok =
            withTimeoutOrNull(sessionTimeoutMs + BUSY_TRIES * BUSY_RETRY_MS) {
                var tries = 0
                while (true) {
                    // Frames queued since the last write: the session echo and a fail reason still count.
                    while (true) {
                        val m = inbox.tryReceive().getOrNull() ?: break
                        if (m.data.contentEquals(open)) echoed = true else failReason(m.data)
                    }
                    bulk(byteArrayOf(0, 0, 0))
                    val reply =
                        withTimeoutOrNull(replyTimeoutMs) {
                            var got: ByteArray? = null
                            while (got == null) {
                                val m = inbox.receive()
                                if (m.data.contentEquals(open)) {
                                    echoed = true
                                } else {
                                    failReason(m.data)
                                    if (m.channel == H5600Channel.CONVOY && m.data.firstOrNull()?.toInt() == KIND_START) got = m.data
                                }
                            }
                            got
                        } ?: throw Fail("the watch did not answer the start")
                    val state = reply.getOrElse(1) { 0 }.toInt() and 0xFF
                    val reason = reply.getOrElse(2) { 0 }.toInt() and 0xFF
                    if (state == 0) break
                    when (reason) {
                        1 -> throw Fail("the watch battery is too low for the log transfer")
                        2 -> throw Fail("the watch is too cold for the log transfer")
                    }
                    if (++tries >= BUSY_TRIES) throw Fail("the watch stayed busy (reason $reason)")
                    delay(BUSY_RETRY_MS)
                }
                while (!echoed) {
                    val m = inbox.receive()
                    if (m.data.contentEquals(open)) echoed = true else failReason(m.data)
                }
                true
            }
        if (ok == null) throw Fail(if (echoed) "the watch did not answer the start" else "the watch did not open the session")
        paramsSent = true
        bulk(ByteArray(10).also { it[0] = 4 })
        awaitBulk(KIND_PARAMS) ?: throw Fail("no answer to the connection parameters")
        bulk(byteArrayOf(4, 1, 0x18, 0, 0x18, 0, 0, 0, 0xDC.toByte(), 5))
        awaitBulk(KIND_PARAMS) ?: throw Fail("no answer to the interval")
        bulk(ByteArray(14).also { it[0] = 6 })
        val sizes = awaitBulk(KIND_SIZES) ?: throw Fail("no answer to the transfer parameters")
        bulk(sizes)
        awaitBulk(KIND_SIZES)
    }

    /** Kind `03` (fail reason) ends the run, e.g. `03 01`. */
    private fun failReason(data: ByteArray) {
        if (data.firstOrNull()?.toInt() == ABORTED && data.size == 2) {
            throw Fail("the watch refused the transfer (fail reason ${data[1].toInt() and 0xFF})")
        }
    }

    /**
     * A block chain from [first]: blocks are read until their payloads hold [announced] bytes or a block has no next
     * one; the chain is closed with `04 cat` after its last block.
     */
    private suspend fun chain(
        category: Int,
        first: Int,
        announced: Long,
    ): ByteArray? {
        if (announced <= 0L || first == 0 || first == -1) return ByteArray(0)
        val acc = java.io.ByteArrayOutputStream()
        val seen = HashSet<Int>()
        var addr: Int? = first
        var asked = false
        while (addr != null && seen.add(addr) && acc.size() < announced && seen.size <= MAX_BLOCKS) {
            val block = read(category, addr.toLong() and 0xFFFFFFFFL, MoveActivityLogCodec.LOG_BLOCK_SIZE, BLOCK_CHUNK) ?: return null
            asked = true
            val (payload, next) = MoveActivityLogCodec.parseBlock(block, isGpsBlock = false)
            acc.write(payload)
            addr = next
        }
        if (asked) drsp(byteArrayOf(0x04, category.toByte()))
        val all = acc.toByteArray()
        return if (all.size > announced) all.copyOf(announced.toInt()) else all
    }

    private class ReadCall(val category: Int, val length: Int, val chunk: Int, val ours: ByteArray) {
        var resent = false
        var asm = WorkoutChunkAssembler(length, chunk)
        var stale: ByteArray? = null
        var bad = 0

        fun restart() {
            asm = WorkoutChunkAssembler(length, chunk)
            stale = null
            bad = 0
        }
    }

    private sealed class ReadStep {
        object Next : ReadStep()

        object Again : ReadStep()

        class End(val bytes: ByteArray?) : ReadStep()
    }

    /** One read with one retry of a sector and one retry of the whole read. */
    private suspend fun read(
        category: Int,
        address: Long,
        length: Int,
        chunk: Int,
    ): ByteArray? {
        val r = ReadCall(category, length, chunk, request(category, address, length))
        repeat(2) {
            r.restart()
            if (category == CAT_DATA || category == CAT_LAPS) delay(blockGapMs)
            drsp(r.ours)
            while (true) {
                val m = withTimeoutOrNull(readTimeoutMs) { inbox.receive() }
                if (m == null) {
                    log("Move logs: read %02X nothing in %d s (%d of %d bytes)".format(category, readTimeoutMs / 1000, r.asm.receivedBytes, length))
                    return null
                }
                when (val step = onReadFrame(r, m)) {
                    is ReadStep.Next -> continue
                    is ReadStep.Again -> break
                    is ReadStep.End -> return step.bytes
                }
            }
        }
        return null
    }

    private suspend fun onReadFrame(
        r: ReadCall,
        m: WorkoutMsg,
    ): ReadStep {
        if (m.channel == H5600Channel.CONVOY) {
            if (r.stale == null && m.data.size > 1 && m.data[0] == BULK_DATA) r.asm.feed(m.data.copyOfRange(1, m.data.size))
            if (m.data.firstOrNull()?.toInt() == ABORTED && m.data.size == 2) return ReadStep.End(null)
            return ReadStep.Next
        }
        if (isOtherEcho(m.data, r.ours)) {
            r.stale = m.data
            return ReadStep.Next
        }
        val kind = m.data.firstOrNull()?.toInt()
        val replay = r.stale
        if (replay != null && (kind == SECTOR_END || kind == ALL_SENT)) {
            // The watch replayed its last read: answer it, drop its bytes and ask ours again (once per read).
            drsp(echo(m.data, replay[1].toInt() and 0xFF))
            if (r.resent) return ReadStep.End(null)
            r.resent = true
            r.stale = null
            r.asm = WorkoutChunkAssembler(r.length, r.chunk)
            delay(blockGapMs)
            drsp(r.ours)
            return ReadStep.Next
        }
        return when (kind) {
            SECTOR_END -> {
                if (r.asm.endSector()) {
                    drsp(echo(m.data, r.category))
                    r.asm.result()?.let { ReadStep.End(it) } ?: ReadStep.Next
                } else if (++r.bad >= 2) {
                    ReadStep.End(null)
                } else {
                    r.asm.dropSector()
                    drsp(byteArrayOf(0x08, r.category.toByte()))
                    ReadStep.Next
                }
            }
            DROP_SECTOR -> {
                r.asm.dropSector()
                ReadStep.Next
            }
            ALL_SENT -> {
                drsp(echo(m.data, r.category))
                drsp(byteArrayOf(0x04, r.category.toByte()))
                val result = r.asm.result()
                if (result != null) {
                    ReadStep.End(result)
                } else {
                    drsp(byteArrayOf(0x03, sessionCategoryFor(r.category).toByte()))
                    ReadStep.Again
                }
            }
            ABORTED -> ReadStep.End(null)
            else -> ReadStep.Next
        }
    }

    private suspend fun awaitBulk(kind: Int): ByteArray? =
        withTimeoutOrNull(replyTimeoutMs) {
            var got: ByteArray? = null
            while (got == null) {
                val m = inbox.receive()
                if (m.channel == H5600Channel.CONVOY && m.data.firstOrNull()?.toInt() == kind) got = m.data
            }
            got
        }

    private suspend fun finish(abort: Boolean) {
        if (paramsSent) {
            bulk(ByteArray(10).also { it[0] = 4 })
            awaitBulk(KIND_PARAMS)
            bulk(byteArrayOf(4, 1, 0x30, 1, 0x40, 1, 4, 0, 0xDC.toByte(), 5))
            awaitBulk(KIND_PARAMS)
        }
        close(abort)
    }

    private fun close(abort: Boolean) {
        sessionOpen = false
        drsp(byteArrayOf(if (abort) 0x03 else 0x04, CAT_SESSION.toByte()))
    }

    private fun drsp(data: ByteArray) {
        log("Move logs: tx ${hex(data)}")
        link.drsp(data)
    }

    private fun bulk(data: ByteArray) {
        log("Move logs: tx bulk ${hex(data)}")
        link.bulk(data)
    }

    private fun hex(b: ByteArray) = b.joinToString(" ") { "%02X".format(it) }

    private fun isOtherEcho(
        frame: ByteArray,
        ours: ByteArray,
    ): Boolean = frame.size == ours.size && frame[0].toInt() == 0 && (frame[1].toInt() and 0xFF) in CAT_GROUP..CAT_LAPS && !frame.contentEquals(ours)

    private fun echo(
        frame: ByteArray,
        category: Int,
    ): ByteArray = if (frame.size >= 2) frame.copyOf() else byteArrayOf(frame[0], category.toByte())

    companion object {
        const val CAT_SESSION = 0x1C
        const val CAT_GROUP = MoveActivityLogCodec.CATEGORY_ACT_LOG_GROUP_HEADER
        const val CAT_HEADER = MoveActivityLogCodec.CATEGORY_ACT_LOG_HEADER
        const val CAT_DATA = MoveActivityLogCodec.CATEGORY_ACT_LOG_DATA
        const val CAT_LAPS = MoveActivityLogCodec.CATEGORY_ACT_LAP_DATA
        const val HEADER_CHUNK = 256
        const val BLOCK_CHUNK = 512
        private const val KIND_START = 0x00
        private const val KIND_PARAMS = 0x04
        private const val KIND_SIZES = 0x06
        private const val BULK_DATA: Byte = 0x05
        private const val SECTOR_END = 0x07
        private const val DROP_SECTOR = 0x06
        private const val ALL_SENT = 0x09
        private const val ABORTED = 0x03
        private const val BUSY_TRIES = 15
        private const val BUSY_RETRY_MS = 2_000L
        private const val MAX_BLOCKS = 256
        const val BLOCK_GAP_MS = 300L

        /** An abort inside the block categories names the session category. */
        fun sessionCategoryFor(category: Int): Int = if (category == CAT_DATA || category == CAT_LAPS || category == 16 || category == 14) CAT_SESSION else category

        /** Data request `00 cat address(LE32) length(LE32)`. */
        fun request(
            category: Int,
            address: Long,
            length: Int,
        ): ByteArray {
            val b = ByteArray(10)
            b[1] = category.toByte()
            for (i in 0 until 4) {
                b[2 + i] = (address shr (8 * i)).toByte()
                b[6 + i] = (length shr (8 * i)).toByte()
            }
            return b
        }
    }
}
