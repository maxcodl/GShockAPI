package org.avmedia.gshockapi.io

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveLogTransferTest {
    /** A watch that answers the session frames and serves [memory] (category to address to bytes). */
    private class FakeWatch(
        val inbox: Channel<WorkoutMsg>,
        val memory: Map<Int, Map<Long, ByteArray>>,
    ) : WorkoutLink {
        val drspSent = mutableListOf<ByteArray>()
        val bulkSent = mutableListOf<ByteArray>()

        override fun drsp(data: ByteArray) {
            drspSent += data
            if (data[0].toInt() != 0) return
            val cat = data[1].toInt() and 0xFF
            if (cat == MoveLogTransfer.CAT_SESSION) {
                inbox.trySend(WorkoutMsg(H5600Channel.DRSP, data.copyOf()))
                return
            }
            var address = 0L
            for (i in 0 until 4) address = address or ((data[2 + i].toLong() and 0xFF) shl (8 * i))
            val bytes = memory[cat]?.get(address) ?: return
            val chunk = if (bytes.size > 256) 512 else 256
            var at = 0
            while (at < bytes.size) {
                val take = minOf(chunk, bytes.size - at)
                val inv = ByteArray(take) { (bytes[at + it].toInt() xor 0xFF).toByte() }
                val crc = WorkoutCodec.crc16Kermit(inv)
                inbox.trySend(WorkoutMsg(H5600Channel.CONVOY, byteArrayOf(5) + inv + byteArrayOf(crc.toByte(), (crc shr 8).toByte())))
                at += take
            }
            val end = if (bytes.size > 256) 0x07 else 0x09
            inbox.trySend(WorkoutMsg(H5600Channel.DRSP, ByteArray(10).also { it[0] = end.toByte(); it[1] = cat.toByte() }))
        }

        override fun bulk(data: ByteArray) {
            bulkSent += data
            when (data[0].toInt()) {
                0 -> inbox.trySend(WorkoutMsg(H5600Channel.CONVOY, byteArrayOf(0, 0, 0)))
                4 -> inbox.trySend(WorkoutMsg(H5600Channel.CONVOY, data.copyOf()))
                6 -> inbox.trySend(WorkoutMsg(H5600Channel.CONVOY, ByteArray(14).also { it[0] = 6; it[1] = 0xF4.toByte(); it[6] = 0x10 }))
            }
        }
    }

    private fun le(
        b: ByteArray,
        at: Int,
        v: Long,
        n: Int,
    ) {
        for (i in 0 until n) b[at + i] = (v shr (8 * i)).toByte()
    }

    private fun block(
        payload: ByteArray,
        next: Long?,
    ): ByteArray {
        val b = ByteArray(4096) { 0xFF.toByte() }
        le(b, 1, payload.size.toLong(), 2)
        if (next != null) le(b, 6, next, 4)
        payload.copyInto(b, 16)
        return b
    }

    @Test
    fun readsANewLogWithChainedDataBlocksAndLapsWithoutMarkingIt() =
        runBlocking {
            val group = ByteArray(256) { 0xFF.toByte() }
            group[0] = 0xFE.toByte() // slot 0 holds a log, not yet read by the app (byte 138 bit 0 still 1)
            val header = ByteArray(256)
            header[0] = 0x02 // no GPS
            le(header, 132, 20, 4)
            le(header, 140, 8, 4)
            le(header, 149, 2026, 2)
            header[151] = 12
            header[152] = 10
            header[153] = 7
            header[154] = 30
            header[155] = 5
            le(header, 163, 0x1000, 4)
            le(header, 167, 0x3000, 4)
            val first = ByteArray(12) { (it + 1).toByte() }
            val second = ByteArray(8) { (it + 50).toByte() }
            val laps = ByteArray(8) { (it + 100).toByte() }
            val memory =
                mapOf(
                    29 to mapOf(0x46A000L to group),
                    30 to mapOf(0x46A100L to header),
                    31 to mapOf(0x1000L to block(first, 0x2000), 0x2000L to block(second, null)),
                    32 to mapOf(0x3000L to block(laps, null)),
                )
            val inbox = Channel<WorkoutMsg>(Channel.UNLIMITED)
            val watch = FakeWatch(inbox, memory)
            val result =
                MoveLogTransfer(watch, inbox, replyTimeoutMs = 1_000L, sessionTimeoutMs = 1_000L, readTimeoutMs = 1_000L, blockGapMs = 0L).run()

            assertNull(result.error)
            assertEquals(1, result.records.size)
            val rec = result.records[0]
            assertEquals(0, rec.slot)
            assertFalse(rec.hasGps)
            assertEquals(2026, rec.startUtc?.year)
            assertEquals(7, rec.startUtc?.hour)
            assertArrayEquals(first + second, rec.activityBytes)
            assertArrayEquals(laps, rec.lapBytes)
            // Ends the session and writes no fetched mark (bulk kind 07).
            assertArrayEquals(byteArrayOf(0x04, 0x1C), watch.drspSent.last())
            assertTrue(watch.bulkSent.none { it[0].toInt() == 7 })
        }

    @Test
    fun noNewLogsEndsCleanly() =
        runBlocking {
            val group = ByteArray(256) { 0xFF.toByte() }
            val inbox = Channel<WorkoutMsg>(Channel.UNLIMITED)
            val watch = FakeWatch(inbox, mapOf(29 to mapOf(0x46A000L to group)))
            val result = MoveLogTransfer(watch, inbox, replyTimeoutMs = 1_000L, sessionTimeoutMs = 1_000L, readTimeoutMs = 1_000L, blockGapMs = 0L).run()
            assertNull(result.error)
            assertTrue(result.records.isEmpty())
        }

    @Test
    fun aMissingReadIsReportedAndTheSessionAborted() =
        runBlocking {
            val inbox = Channel<WorkoutMsg>(Channel.UNLIMITED)
            val watch = FakeWatch(inbox, emptyMap())
            val result = MoveLogTransfer(watch, inbox, replyTimeoutMs = 300L, sessionTimeoutMs = 300L, readTimeoutMs = 200L, blockGapMs = 0L).run()
            assertNotNull(result.error)
            assertArrayEquals(byteArrayOf(0x03, 0x1C), watch.drspSent.last())
        }

    @Test
    fun blockLayoutUsesSizeAtByte1AndNextAtByte6ForActivityAndByte0And5ForGps() {
        val act = block(byteArrayOf(9, 8, 7), 0x4000)
        val (payload, next) = MoveActivityLogCodec.parseBlock(act, isGpsBlock = false)
        assertArrayEquals(byteArrayOf(9, 8, 7), payload)
        assertEquals(0x4000, next)

        val gps = ByteArray(64) { 0xFF.toByte() }
        le(gps, 0, 2, 2)
        le(gps, 5, 0x5000, 4)
        gps[16] = 1
        gps[17] = 2
        val (gpsPayload, gpsNext) = MoveActivityLogCodec.parseBlock(gps, isGpsBlock = true)
        assertArrayEquals(byteArrayOf(1, 2), gpsPayload)
        assertEquals(0x5000, gpsNext)

        // One 0xFF byte in the next address means there is no next block.
        val last = block(byteArrayOf(1), 0x00FF1000)
        assertNull(MoveActivityLogCodec.parseBlock(last).second)
    }

    @Test
    fun headerGivesLapSizeAndFirstLapBlock() {
        val header = ByteArray(256)
        le(header, 140, 300, 4)
        le(header, 167, 0x7000, 4)
        val h = MoveActivityLogCodec.parseActivityHeader(3, header)!!
        assertEquals(300L, h.totalLapSize)
        assertEquals(0x7000, h.firstLapAddress)
    }

    @Test
    fun stepReplyIsCollectedOverSeveralFramesByItsLength() {
        // Decoded: length 13, 26-12-11 09:15, 629 steps, 25 kcal, then two more bytes.
        val decoded = byteArrayOf(13, 0, 26, 12, 11, 9, 15, 0x75, 0x02, 0, 0, 25, 0, 7, 8)
        val raw = ByteArray(decoded.size) { (decoded[it].toInt() xor 0xFF).toByte() }
        val asm = MoveActivityLogCodec.StepReplyAssembler()
        assertFalse(asm.feed(raw.copyOfRange(0, 9)))
        assertTrue(asm.feed(raw.copyOfRange(9, raw.size)))
        assertArrayEquals(decoded, asm.result())
        val reply = MoveActivityLogCodec.parseStepReply(asm.result())!!
        assertEquals(629, reply.steps)
        assertEquals(25, reply.kcal)
        assertEquals(2026, reply.timestamp?.year)
        assertEquals(15, reply.timestamp?.minute)
    }

    @Test
    fun stepReplyWithoutKcalOrDataYet() {
        val decoded = byteArrayOf(9, 0, 26, 12, 11, 0, 0, 0xFE.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
        val reply = MoveActivityLogCodec.parseStepReply(decoded)!!
        assertEquals(0, reply.steps)
        assertNull(reply.kcal)
        assertNull(MoveActivityLogCodec.parseStepReply(ByteArray(10)))
    }
}
