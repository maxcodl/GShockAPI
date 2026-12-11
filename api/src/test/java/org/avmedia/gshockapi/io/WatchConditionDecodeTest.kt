package org.avmedia.gshockapi.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Class 0x28: byte 1 battery (unsigned), byte 2 temperature in °C (signed). */
class WatchConditionDecodeTest {
    private fun decode(frame: String, low: Int, high: Int) =
        WatchConditionIOFunctional.decode(frame, low, high).getOrThrow()

    @Test
    fun aFullSixStepBatteryIsAHundredPercent() {
        val v = decode("28061A0000F7000000", 0, 6)
        assertEquals(100, v.batteryLevel)
        assertEquals(26, v.temperature)
    }

    @Test
    fun eachOfTheSixStepsRoundTripsThroughThePercent() {
        for (step in 0..6) {
            val frame = "28%02X1400000000000000".format(step)
            val pct = decode(frame, 0, 6).batteryLevel
            assertEquals("step $step", step, (pct * 6 + 50) / 100)
        }
    }

    @Test
    fun temperatureBelowZeroIsNegative() {
        assertEquals(-5, decode("2806FB000000000000", 0, 6).temperature)
    }

    @Test
    fun aBatteryByteAbove127IsReadUnsigned() {
        // 0..200 range: 0xB4 = 180 is 90 %, not a negative clamped to 0.
        assertEquals(90, decode("28B414000000000000", 0, 200).batteryLevel)
    }

    @Test
    fun theTenStepRangeStillScales() {
        assertEquals(50, decode("280E14000000000000", 9, 19).batteryLevel)
    }

    @Test
    fun aShortFrameFails() {
        assertTrue(WatchConditionIOFunctional.decode("2806", 0, 6).isFailure)
    }
}
