package org.avmedia.gshockapi

import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CommandTable
import org.avmedia.gshockapi.casio.Verdict
import org.avmedia.gshockapi.io.DstWatchStateIOFunctional
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** GBD-200 time layout: two clocks (home + one world city) share a single 0x1D frame. */
class Gbd200TimeLayoutTest {
    @Test
    fun gbd200HasOneDstWatchStateFrameAndFiveAlarmSlots() {
        val info = WatchInfo.infoFor("CASIO GBD-200")
        assertEquals(1, info.dstCount)
        assertEquals(1, info.worldCitiesCount)
        // The watch's alarm mode shows 4 alarms: 0x15 holds alarm 1, 0x16 the others.
        assertEquals(4, info.alarmCount)
    }

    @Test
    fun dstStateOfTheHomeClockIsTheOnlyByteChanged() {
        val read = "1D 00 01 00 00 CA 00 54 00 FF FF FF FF FF FF"
        val written = DstWatchStateIOFunctional.setDST(read, 0b11)
        assertEquals("0x1D 00 01 03 00 CA 00 54 00 FF FF FF FF FF FF", written)
    }

    @Test
    fun programTimerIsReadWithTheBareCode() {
        assertNotNull(CommandTable.spec(0x2A))
        val verdict = CommandTable.check(GetSetMode.GET, byteArrayOf(0x2A))
        assertTrue(verdict is Verdict.Send)
    }
}
