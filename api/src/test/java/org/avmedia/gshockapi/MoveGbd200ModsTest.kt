package org.avmedia.gshockapi

import org.avmedia.gshockapi.io.MoveSettingCodecs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MoveGbd200ModsTest {
    private fun hex(s: String): ByteArray = s.split(" ").map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun alertAnimationBitIsFrameByteFive() {
        val live = hex("11 00 00 00 06 00 00 00 00 00 01 00 80 20 00")
        assertTrue(MoveSettingCodecs.parseBleExtraAlerts(live)!!.animation)
        val off = MoveSettingCodecs.withBleAlertAnimation(live, false)!!
        assertArrayEquals(hex("11 00 00 00 06 40 00 00 00 00 01 00 80 20 00"), off)
        assertFalse(MoveSettingCodecs.parseBleExtraAlerts(off)!!.animation)
        assertArrayEquals(live, MoveSettingCodecs.withBleAlertAnimation(off, true))
        assertEquals(setOf(5), MoveSettingCodecs.BLE_FLAG_BYTE_5)
    }

    @Test
    fun timerNameIndicesAreOnlyOneToFive() {
        assertNull(MoveSettingCodecs.timerNameRequest(0))
        assertNull(MoveSettingCodecs.timerNameRequest(6))
        assertNull(MoveSettingCodecs.encodeTimerName(0, "X"))
        assertNull(MoveSettingCodecs.encodeTimerName(6, "X"))
        assertArrayEquals(byteArrayOf(0x44, 0x05), MoveSettingCodecs.timerNameRequest(5))
    }

    @Test
    fun timerNameRoundTrip() {
        val live = hex("44 01 57 4F 52 4B 4F 55 54 5F 31 00 00 00 00 00 00 00 00 00")
        assertEquals("WORKOUT_1", MoveSettingCodecs.parseTimerName(live, 1))
        assertNull(MoveSettingCodecs.parseTimerName(live, 2))
        val written = MoveSettingCodecs.encodeTimerName(1, "mod_test")!!
        assertArrayEquals(hex("44 01 4D 4F 44 5F 54 45 53 54 00 00 00 00 00 00 00 00 00 00"), written)
        assertEquals(20, written.size)
    }

    @Test
    fun timerNameIsCleanedAndCut() {
        // The watch takes A-Z 0-9 / + - _ ! ? & only, a space becomes _, at most 14 shown.
        assertEquals("RUN_5K!", MoveSettingCodecs.cleanTimerName("Run 5k!é."))
        assertEquals("A/B+C?&", MoveSettingCodecs.cleanTimerName("a/b+c?&"))
        assertEquals(14, MoveSettingCodecs.cleanTimerName("A".repeat(30)).length)
        assertNull(MoveSettingCodecs.encodeTimerName(3, "..."))
        assertEquals(20, MoveSettingCodecs.encodeTimerName(3, "A".repeat(30))!!.size)
    }

    @Test
    fun mainMenuFrameIsOnlyTheWatchsOwn() {
        org.junit.Assert.assertTrue(org.avmedia.gshockapi.protocols.MoveProtocol.isMainMenu("3D 01 00 00"))
        org.junit.Assert.assertFalse(org.avmedia.gshockapi.protocols.MoveProtocol.isMainMenu("3D 30 01 00"))
        org.junit.Assert.assertFalse(org.avmedia.gshockapi.protocols.MoveProtocol.isMainMenu("3D 10"))
    }

    @Test
    fun runFaceSlots() {
        val live = hex("3E 00 01 02 03 04 05 07 00 09")
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 7, 0, 9), MoveSettingCodecs.parseRunFace(live))
        assertArrayEquals(hex("3E 00 01 02 03 04 05 06 00 09"), MoveSettingCodecs.withRunFaceSlot(live, 6, 6))
        assertNull(MoveSettingCodecs.withRunFaceSlot(live, 9, 1))
        assertNull(MoveSettingCodecs.withRunFaceSlot(live, 0, 10))
        assertNull(MoveSettingCodecs.parseRunFace(hex("3E 00 01")))
    }

    @Test
    fun findWatchFrames() {
        assertArrayEquals(byteArrayOf(0x01, 0x02), MoveSettingCodecs.encodeFindWatch(true))
        assertArrayEquals(byteArrayOf(0x01, 0x00), MoveSettingCodecs.encodeFindWatch(false))
    }

    @Test
    fun versionFields() {
        val v = MoveSettingCodecs.parseWatchVersion(hex("20 23 07 00 03 00 00 00 00 00 00 00 03 17 00 00 00 00 00 00"))
        assertNotNull(v)
        assertEquals(MoveSettingCodecs.WatchVersion(0x23, 0x07, 0x03, 0x03, 0x17), v)
        assertNull(MoveSettingCodecs.parseWatchVersion(hex("20 23 07")))
        assertEquals(
            listOf(
                Triple("DST rule", "DSTRULE", "23"), Triple("DST ID", "DSTID", "07"), Triple("Factory version", "M 1FACT", "03"),
                Triple("Watch ROM / BLE ID", "M 1ROM / ID", "03"), Triple("BLE firmware version", "VER", "17"),
            ),
            v!!.labelled(),
        )
    }

    @Test
    fun runFaceFieldNames() {
        // The live frame's places, as the watch's run pages show them.
        val names = MoveSettingCodecs.parseRunFace(hex("3E 00 01 02 03 04 05 07 00 09"))!!.map { MoveSettingCodecs.runFaceFieldName(it) }
        assertEquals(listOf("Split time", "Distance", "Pace", "Lap time", "Lap distance", "Lap pace", "Speed", "Split time", "Calories"), names)
        assertEquals(MoveSettingCodecs.RUN_FACE_VALUES.toSet(), MoveSettingCodecs.RUN_FACE_FIELD_NAMES.keys)
        assertEquals(setOf(6, 8), MoveSettingCodecs.RUN_FACE_UNVERIFIED)
        assertTrue(MoveSettingCodecs.RUN_FACE_UNVERIFIED.all { MoveSettingCodecs.runFaceFieldName(it).endsWith("?)") })
        assertEquals("Field 12", MoveSettingCodecs.runFaceFieldName(12))
    }
}
