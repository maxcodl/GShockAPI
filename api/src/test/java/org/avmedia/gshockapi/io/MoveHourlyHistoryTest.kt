package org.avmedia.gshockapi.io

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Test

class MoveHourlyHistoryTest {
    private fun frame(vararg tail: Int): ByteArray {
        // length(2) 2026-12-11 04:38, 304 steps, 11 kcal, 4 unknown bytes, byte 17 = 0 (history follows)
        val head = intArrayOf(0, 0, 26, 12, 11, 4, 38, 0x30, 0x01, 0, 0, 11, 0, 0, 0, 0, 0, 0)
        return (head + tail).map { it.toByte() }.toByteArray()
    }

    @Test
    fun stepsAndKcalGoBackOneHourEach() {
        val d = frame(0x04, 4, 0, 100, 0, 200, 0, 0x05, 4, 0, 5, 0, 0xFE, 0xFF)
        val hours = MoveActivityLogCodec.parseHourlyHistory(d)
        assertEquals(2, hours.size)
        assertEquals(MoveActivityLogCodec.HourSample(LocalDateTime.of(2026, 12, 11, 3, 0), 100, 5), hours[0])
        assertEquals(MoveActivityLogCodec.HourSample(LocalDateTime.of(2026, 12, 11, 2, 0), 200, 0), hours[1])
    }

    @Test
    fun noHistoryWhenByte17IsNotZero() {
        val d = frame(0x04, 2, 0, 100, 0).also { it[17] = 1 }
        assertEquals(emptyList<MoveActivityLogCodec.HourSample>(), MoveActivityLogCodec.parseHourlyHistory(d))
    }

    @Test
    fun todayKeepsTheRestOfTheTotalInTheCurrentHour() {
        val now = LocalDateTime.of(2026, 12, 11, 10, 8)
        val past = listOf(org.avmedia.gshockapi.model.HourSteps(LocalDateTime.of(2026, 12, 11, 9, 0), 100, null))
        val slots = MoveActivityLogIO.todayByHour(now, 304, past)
        assertEquals(100, slots[9])
        assertEquals(204, slots[10])
    }
}
