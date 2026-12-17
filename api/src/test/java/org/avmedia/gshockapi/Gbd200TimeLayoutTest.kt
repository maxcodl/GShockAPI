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
        // Both slots' 0x1E / 0x1F are written: a home city change stuck only so (GBD-200, 2026-12-17).
        assertEquals(2, info.worldCitiesCount)
        // 4 alarms on the watch: 0x15 = alarm 1, 0x16 = alarms 2..4 + one unused slot.
        assertEquals(4, info.alarmCount)
    }

    @Test
    fun homeCityChangeWritesBackLocationAnd2f45AsRead() {
        // Order that changed DELHI to KOLKATA: 1D, 1E 00, 1E 01, 24 00, 24 01, 1F 00, 1F 01, 2F, 45, 09.
        val toHex = { l: List<ByteArray> -> l.map { it.joinToString(" ") { b -> "%02X".format(b) } } }
        assertEquals(listOf("24 00", "24 01"), toHex(org.avmedia.gshockapi.io.TimeIOFunctional.GBD200_AFTER_DST_SETTINGS))
        assertEquals(listOf("2F", "45"), toHex(org.avmedia.gshockapi.io.TimeIOFunctional.GBD200_AFTER_CITY_NAMES))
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
