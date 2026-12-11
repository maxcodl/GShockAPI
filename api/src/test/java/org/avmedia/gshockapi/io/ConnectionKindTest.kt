package org.avmedia.gshockapi.io

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Class 0x10 byte 8: the kind of connection, and the button mapping built on it. */
class ConnectionKindTest {
    private fun frame(kind: Int) = "101762073885CD7F" +"%02X".format(kind) + "030FFFFFFFFF24000000"

    @Test
    fun theKindIsByteEightOfTheFrame() {
        assertEquals(4, ButtonPressedIOFunctional.parseConnectionKind(frame(4)))
        assertEquals(14, ButtonPressedIOFunctional.parseConnectionKind(frame(14)))
        assertEquals(128, ButtonPressedIOFunctional.parseConnectionKind(frame(128)))
    }

    @Test
    fun aShortFrameHasNoKind() {
        assertNull(ButtonPressedIOFunctional.parseConnectionKind("1017620738"))
    }

    @Test
    fun everyKnownKindHasAName() {
        val names =
            mapOf(
                0 to "pairing",
                1 to "reconnect",
                2 to "find phone",
                3 to "auto time sync",
                4 to "get time",
                6 to "stopwatch data",
                10 to "reconnect, always connect",
                11 to "find phone, always connect",
                12 to "get time, always connect",
                13 to "watch woke from sleep, always connect",
                14 to "watch back after link loss, always connect",
                128 to "reconnect after BLE update",
            )
        names.forEach { (kind, name) -> assertEquals("kind $kind", name, ButtonPressedIOFunctional.connectionKindName(kind)) }
        assertEquals("unknown", ButtonPressedIOFunctional.connectionKindName(null))
        assertEquals("not known (99)", ButtonPressedIOFunctional.connectionKindName(99))
    }

    @Test
    fun theButtonMappingIsUnchanged() {
        assertEquals(IO.WatchButton.LOWER_LEFT, ButtonPressedIOFunctional.parseButtonPress(frame(1)).getOrThrow())
        assertEquals(IO.WatchButton.FIND_PHONE, ButtonPressedIOFunctional.parseButtonPress(frame(2)).getOrThrow())
        assertEquals(IO.WatchButton.FIND_PHONE, ButtonPressedIOFunctional.parseButtonPress(frame(11)).getOrThrow())
        assertEquals(IO.WatchButton.NO_BUTTON, ButtonPressedIOFunctional.parseButtonPress(frame(3)).getOrThrow())
        assertEquals(IO.WatchButton.LOWER_RIGHT, ButtonPressedIOFunctional.parseButtonPress(frame(4)).getOrThrow())
        assertEquals(IO.WatchButton.LOWER_RIGHT, ButtonPressedIOFunctional.parseButtonPress(frame(12)).getOrThrow())
        assertEquals(IO.WatchButton.ALLAYS_CONNECTED_CONNECTION, ButtonPressedIOFunctional.parseButtonPress(frame(14)).getOrThrow())
    }
}
