package org.avmedia.gshockapi.io

import com.google.gson.Gson
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.model.Alarm
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class AlarmsIOFunctionalTest {
    @Test fun fiveAlarmSlotsWriteOneAlarmThenFourAlarmPayloads() {
        val alarms = (0..4).map { Alarm(6 + it, 10, enabled = true) }
        val message = JSONObject().put("value", JSONArray(Gson().toJson(alarms))).toString()

        val writes = AlarmsIOFunctional.buildSetCommand(message, alarmCount = 5).getOrThrow()
            .map { it as BLEAction.Write }

        assertEquals(2, writes.size)
        assertEquals(GetSetMode.SET, writes[0].mode)
        assertArrayEquals(byteArrayOf(0x15, 0x40, 0x40, 6, 10), writes[0].data)
        assertEquals(GetSetMode.SET, writes[1].mode)
        assertArrayEquals(
            byteArrayOf(
                0x16,
                0x40, 0x40, 7, 10,
                0x40, 0x40, 8, 10,
                0x40, 0x40, 9, 10,
                0x40, 0x40, 10, 10,
            ),
            writes[1].data,
        )
    }

    @Test fun writesKeepTheSecondByteOfEachSlotAsRead() {
        // GBD-200 read 15 00 00 0d 0b; a write with 0x40 in byte 2 was refused (ATT 0x84).
        val read1 = byteArrayOf(0x15, 0x00, 0x00, 0x0d, 0x0b)
        assertArrayEquals(
            byteArrayOf(0x15, 0x40, 0x00, 0x0e, 0x07),
            AlarmsIOFunctional.keepReadBytes(byteArrayOf(0x15, 0x40, 0x40, 0x0e, 0x07), read1),
        )
        val read2 = ByteArray(17).also { it[0] = 0x16 }
        val sent2 = byteArrayOf(0x16, 0x00, 0x40, 0, 0, 0x00, 0x40, 0, 0, 0x40, 0x40, 7, 30, 0x00, 0x40, 0, 0)
        val kept = AlarmsIOFunctional.keepReadBytes(sent2, read2)
        assertArrayEquals(byteArrayOf(0x16, 0x00, 0x00, 0, 0, 0x00, 0x00, 0, 0, 0x40, 0x00, 7, 30, 0x00, 0x00, 0, 0), kept)
        // GBD-200 shows 4 alarms: 0x16 carries 3 of them; the unused 4th slot is written back as read.
        val readGbd = byteArrayOf(0x16, 0x40, 0, 0x0e, 0x26, 0x40, 0, 0x0e, 0x27, 0x40, 0, 0x0e, 0x28, 0, 0, 0, 0)
        val threeSlots = byteArrayOf(0x16, 0x40, 0x40, 7, 0, 0x40, 0x40, 8, 0, 0x00, 0x40, 9, 0)
        assertArrayEquals(
            byteArrayOf(0x16, 0x40, 0, 7, 0, 0x40, 0, 8, 0, 0x00, 0, 9, 0, 0, 0, 0, 0),
            AlarmsIOFunctional.keepReadBytes(threeSlots, readGbd),
        )
        // No matching read: unchanged.
        assertArrayEquals(sent2, AlarmsIOFunctional.keepReadBytes(sent2, null))
        assertArrayEquals(sent2, AlarmsIOFunctional.keepReadBytes(sent2, read1))
    }
}
