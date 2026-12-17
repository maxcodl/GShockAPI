package org.avmedia.gshockapi

import org.avmedia.gshockapi.casio.HomeCityTable
import org.avmedia.gshockapi.io.DstForWorldCitiesIOFunctional
import org.avmedia.gshockapi.io.DstWatchStateIOFunctional
import org.avmedia.gshockapi.io.TimeIOFunctional
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.LocalDateTime

/** Time and home-city frames, checked against frames a GBD-200 accepted on 2026-12-17 (Thursday). */
class HomeTimeFramesTest {
    private fun hex(s: String) = s.removePrefix("0x").replace(" ", "").uppercase()

    @Test
    fun dayOfWeekIsIsoMondayOneToSundaySeven() {
        // 09 EA 07 0C 11 0B 2D 19 04 ..: 2026-12-17 11:45:25, Thursday = 4.
        val bytes = TimeIOFunctional.prepareCurrentTime(LocalDateTime.of(2026, 12, 17, 11, 45, 25))
        assertEquals("EA070C110B2D1904", bytes.take(8).joinToString("") { "%02X".format(it) })
        assertEquals(7, TimeIOFunctional.prepareCurrentTime(LocalDateTime.of(2026, 12, 20, 0, 0))[7].toInt())
        assertEquals(1, TimeIOFunctional.prepareCurrentTime(LocalDateTime.of(2026, 12, 21, 0, 0))[7].toInt())
    }

    @Test
    fun kolkataHomeCityMatchesAcceptedFrames() {
        val kolkata = HomeCityTable.find("Asia/Kolkata")
        assertNotNull(kolkata)
        // The watch had city 0x0052 (shown as DELHI); the accepted frame carries 0x7643 and DST auto (02).
        val dst = DstWatchStateIOFunctional.setHomeCity("1D 00 01 00 03 52 00 05 00 FF FF FF FF FF", 0x02, kolkata!!.cityNo)
        assertEquals("1D00010203437605" + "00FFFFFFFFFF", hex(dst))
        // +5:30 = 0x16 quarter hours, DST shift 60 min = 04, rule 0.
        val city = DstForWorldCitiesIOFunctional.setHomeCity("1E 00 52 00 16 00 00", 0x16, kolkata)
        assertEquals("1E004376160400", hex(city))
        assertEquals("KOLKATA", kolkata.name)
    }

    @Test
    fun adelaideCarriesItsDstShiftAndRule() {
        // Accepted world-city frame for Adelaide ends 26 04 04 (+9:30, 60 min, rule 4).
        val adelaide = HomeCityTable.find("Australia/Adelaide")!!
        assertEquals(4, adelaide.dstDiff)
        assertEquals(4, adelaide.dstRule)
    }
}
