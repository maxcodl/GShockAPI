package org.avmedia.gshockapi.io

import org.avmedia.gshockapi.AppNotification
import org.avmedia.gshockapi.NotificationType
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationFramesTest {
    @Test
    fun deleteFrameHasIdEventTwoAndEmptyFields() {
        val frame = AppNotificationIO.encodeDeletePacket(0x01020304)
        assertEquals(30, frame.size)
        assertArrayEquals(byteArrayOf(0x04, 0x03, 0x02, 0x01), frame.copyOfRange(0, 4))
        assertEquals(2.toByte(), frame[4])
        assertTrue(frame.copyOfRange(5, 30).all { it == 0.toByte() })
    }

    @Test
    fun addFrameKeepsTheLayout() {
        val n = AppNotification(NotificationType.EMAIL_SMS, "20261211T101500", "Mail", "Bob", "Hi", "", id = 7)
        val frame = AppNotificationIO.encodeNotificationPacket(n)
        assertEquals(7.toByte(), frame[0])
        assertEquals(0.toByte(), frame[4])
        assertEquals(1.toByte(), frame[5])
        assertEquals(6.toByte(), frame[6])
        assertEquals("20261211T101500", String(frame.copyOfRange(7, 22), Charsets.US_ASCII))
        assertEquals(4.toByte(), frame[22])
        assertEquals(0.toByte(), frame[23])
    }

    @Test
    fun truncationNeverSplitsACharacter() {
        assertEquals("ab", AppNotification.truncateUtf8Bytes("abé", 3))
        assertEquals("abé", AppNotification.truncateUtf8Bytes("abé", 4))
        val n = AppNotification.create(NotificationType.GENERIC, "20261211T101500", "A", "T", "é".repeat(150))
        assertFalse(n.text.contains('�'))
        assertTrue(n.text.toByteArray(Charsets.UTF_8).size <= 193)
    }

    @Test
    fun managerLimitsReadTurningAndSizes() {
        // code, command 30, language, 4 x second language, turning (bit 1), required mask, then sizes 32, 64, 0, 200.
        val frame = byteArrayOf(0x3D, 0x30, 0, 0, 0, 0, 0, 0x02, 0, 32, 0, 64, 0, 0, 0, 200.toByte(), 0)
        val l = NotificationManagerCodec.limits(frame)!!
        assertFalse(l.watchOff)
        assertTrue(l.offDuringActivity)
        assertEquals(32, l.appName)
        assertEquals(64, l.title)
        assertEquals(0, l.subtitle)
        assertEquals(200, l.message)
        val off = frame.copyOf().also { it[7] = 1 }
        assertTrue(NotificationManagerCodec.limits(off)!!.watchOff)
        assertNull(NotificationManagerCodec.limits(frame.copyOf(8))!!.appName)
        assertNull(NotificationManagerCodec.limits(byteArrayOf(0x3D, 0x30)))
    }
}
