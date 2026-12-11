package org.avmedia.gshockapi

import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CommandTable
import org.avmedia.gshockapi.casio.Verdict
import org.avmedia.gshockapi.io.MoveSettingCodecs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveBleSettingExtrasTest {
    /** A 0x11 frame with 14 value bytes: others=1, calendar=2, alarm code 5, vibration 1, animation off, confirmation on. */
    private fun frame(): ByteArray =
        byteArrayOf(
            0x11,
            0x41, // call 1, mail 0, others 1
            0x80.toByte(), // calendar 2
            0x00,
            0x51, // alarm 5, vibration 1
            0x40, // animation off
            0xF0.toByte(), 0x00, 0x04, 0x00, 0x00,
            0x40, // availability confirmation on
            0x00, 0x1E, 0x00,
        )

    @Test
    fun extraAlertsAreRead() {
        val extra = MoveSettingCodecs.parseBleExtraAlerts(frame())
        assertNotNull(extra)
        assertEquals(1, extra!!.others)
        assertEquals(2, extra.calendar)
        assertEquals(5, extra.alarm)
        assertFalse(extra.animation)
        assertEquals(true, MoveSettingCodecs.parseBleAvailabilityConfirmation(frame()))
    }

    @Test
    fun writesChangeOnlyTheirBits() {
        val src = frame()
        val others = MoveSettingCodecs.withBleOthersAlert(src, 3)!!
        assertEquals(0x43, others[1].toInt() and 0xFF)
        val calendar = MoveSettingCodecs.withBleCalendarAlert(src, 1)!!
        assertEquals(0x40, calendar[2].toInt() and 0xFF)
        val alarm = MoveSettingCodecs.withBleAlarmAlert(src, 10)!!
        assertEquals(0xA1, alarm[4].toInt() and 0xFF)
        val anim = MoveSettingCodecs.withBleAlertAnimation(src, true)!!
        assertEquals(0x00, anim[5].toInt() and 0xFF)
        val confirm = MoveSettingCodecs.withBleAvailabilityConfirmation(src, false)!!
        assertEquals(0x00, confirm[11].toInt() and 0xFF)
        // Every other byte is untouched.
        for (i in src.indices) if (i != 1) assertEquals(src[i], others[i])
        // The source frame is not changed in place.
        assertEquals(0x41, src[1].toInt())
    }

    @Test
    fun badValuesAndShortFramesAreRefused() {
        assertNull(MoveSettingCodecs.withBleOthersAlert(frame(), 4))
        assertNull(MoveSettingCodecs.withBleCalendarAlert(frame(), -1))
        assertNull(MoveSettingCodecs.withBleAlarmAlert(frame(), 3))
        assertNull(MoveSettingCodecs.parseBleExtraAlerts(byteArrayOf(0x11, 0, 0, 0)))
        assertNull(MoveSettingCodecs.parseBleExtraAlerts(byteArrayOf(0x13) + ByteArray(14)))
        assertNull(MoveSettingCodecs.parseBleAvailabilityConfirmation(byteArrayOf(0x11) + ByteArray(5)))
    }

    @Test
    fun firmwareInformationIsNeverWrittenAndRunModeFaceIsKnown() {
        val write = CommandTable.check(GetSetMode.SET, byteArrayOf(0x84.toByte(), 0x00))
        assertTrue(write is Verdict.Reject)
        val read = CommandTable.check(GetSetMode.GET, byteArrayOf(0x84.toByte()))
        assertTrue(read is Verdict.Send)
        assertNotNull(CommandTable.spec(0x3E))
        assertEquals("run mode face", CommandTable.spec(0x3E)!!.name)
    }
}
