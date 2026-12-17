package org.avmedia.gshockapi.io

import org.avmedia.gshockapi.WatchInfo
import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsIOFunctionalTest {
    @Test fun timeFormatAndIlluminationDurationChangeTheRightBits() {
        val original = intArrayOf(0x13, 0x26, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val updated = SettingsIOFunctional.applyTo(original, mapOf(
            "timeFormat" to "24h",
            "lightDuration" to "4s",
        ))
        assertEquals(0x27, updated[1] and 0xFF)
        assertEquals(0x01, updated[2] and 0xFF)
    }

    @Test fun timeFormatAndIlluminationDurationReadBackMatches() {
        val original = intArrayOf(0x13, 0x26, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val desired = mapOf("timeFormat" to "24h", "lightDuration" to "4s")
        val updated = SettingsIOFunctional.applyTo(original, desired)
        assertEquals(true, SettingsIOFunctional.matchesFields(updated, desired))
    }
}
