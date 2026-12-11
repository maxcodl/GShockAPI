package org.avmedia.gshockapi.casio

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionSetupWriteBackTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun bleSettingWriteBackClearsBits2And3OfValueByte4Only() {
        // Frame = code + value; value byte 4 is frame index 5.
        val read = bytes(0x11, 0x0A, 0x0A, 0x0A, 0x06, 0xFF, 0x12, 0x34)
        val written = ConnectionSetup.writeBackValue(0x11, read)
        assertArrayEquals(bytes(0x11, 0x0A, 0x0A, 0x0A, 0x06, 0xF3, 0x12, 0x34), written)
        // The read frame itself is not changed.
        assertEquals(0xFF.toByte(), read[5])
    }

    @Test
    fun bleSettingWriteBackKeepsAClearValueAsItIs() {
        val read = bytes(0x11, 1, 2, 3, 4, 0x01, 6)
        assertArrayEquals(read, ConnectionSetup.writeBackValue(0x11, read))
    }

    @Test
    fun connectionParameterWriteBackSetsSupervisionTimeoutTo1500() {
        val read = bytes(0x3A, 0x00, 0x18, 0x00, 0x28, 0x00, 0x04, 0x00, 0x90, 0x01, 0x77)
        val written = ConnectionSetup.writeBackValue(0x3A, read)
        assertArrayEquals(bytes(0x3A, 0x00, 0x18, 0x00, 0x28, 0x00, 0x04, 0x00, 0xDC, 0x05, 0x77), written)
        val timeout = (written[8].toInt() and 0xFF) or ((written[9].toInt() and 0xFF) shl 8)
        assertEquals(1500, timeout)
    }

    @Test
    fun otherCodesAreWrittenBackUnchanged() {
        val read = bytes(0x3B, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10)
        assertArrayEquals(read, ConnectionSetup.writeBackValue(0x3B, read))
    }

    @Test
    fun onlyNormalAndAlwaysConnectKindsTouchTheBleSetting() {
        listOf(0, 1, 5, 9, 10).forEach { assertTrue("kind $it", it in ConnectionSetup.BLE_SETTING_KINDS) }
        listOf(2, 3, 4, 6, 7, 8, 11, 12, 13, 14, 17, 128).forEach { assertFalse("kind $it", it in ConnectionSetup.BLE_SETTING_KINDS) }
    }
}
