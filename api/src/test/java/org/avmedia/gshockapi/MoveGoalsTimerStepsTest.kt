package org.avmedia.gshockapi

import org.avmedia.gshockapi.io.MoveSettingCodecs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MoveGoalsTimerStepsTest {
    private fun hex(s: String) = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun goalsRoundTrip() {
        // Step goal 8500, kcal 2300, month 30 km, month 6 h, day 5 km .
        val frame = hex("43 34 21 00 FC 08 2C 01 00 68 01 E8 03 00 00 00 00")
        val g = MoveSettingCodecs.parseGoals(frame)!!
        assertEquals(MoveSettingCodecs.Goals(2300, 30_000, 360, 5_000), g)
        val zeroed = hex("43 34 21 00 00 00 00 00 00 00 00 00 00 00 00 00 00")
        assertArrayEquals(frame, MoveSettingCodecs.withGoals(zeroed, g))
        assertNull(MoveSettingCodecs.parseGoals(hex("42 00")))
    }

    @Test
    fun intervalTimerRoundTrip() {
        // Repeat 13, steps 1'02" 3'04" 5'06" 7'08" 9'10" (BCD, seconds first).
        val frame = hex("2A 0D 02 01 00 04 03 00 06 05 00 08 07 00 10 09 00")
        val t = MoveSettingCodecs.parseIntervalTimer(frame)!!
        assertEquals(13, t.repeat)
        assertEquals(listOf(62, 184, 306, 428, 550), t.stepSeconds)
        assertArrayEquals(frame, MoveSettingCodecs.encodeIntervalTimer(t))
        assertArrayEquals(
            hex("2A 01 11 00 00 22 00 00 00 00 00 44 00 00 55 00 00"),
            MoveSettingCodecs.encodeIntervalTimer(MoveSettingCodecs.IntervalTimer(1, listOf(11, 22, 0, 44, 55))),
        )
        assertEquals(listOf(0, 0, 0, 0, 3600), MoveSettingCodecs.parseIntervalTimer(MoveSettingCodecs.encodeIntervalTimer(MoveSettingCodecs.IntervalTimer(20, listOf(0, 0, 0, 0, 3600)))!!)!!.stepSeconds)
        assertNull(MoveSettingCodecs.encodeIntervalTimer(MoveSettingCodecs.IntervalTimer(21, List(5) { 10 })))
        assertNull(MoveSettingCodecs.encodeIntervalTimer(MoveSettingCodecs.IntervalTimer(1, List(5) { 3601 })))
    }

    @Test
    fun rewriteStepsIsTwoFramesTodayFirst() {
        val frames = MoveSettingCodecs.encodeRewriteSteps(listOf(853, 200_000, 0, 1, 2, 3, 4, 70_000))
        assertEquals(2, frames.size)
        assertArrayEquals(hex("4D 00 55 03 00 00 9F 86 01 00 00 00 00 00 01 00 00 00"), frames[0])
        assertArrayEquals(hex("4D 01 02 00 00 00 03 00 00 00 04 00 00 00 70 11 01 00"), frames[1])
    }
}
