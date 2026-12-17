package org.avmedia.gshockapi

import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.casio.CommandTable
import org.avmedia.gshockapi.casio.ConnectionKeepAlive
import org.avmedia.gshockapi.casio.NotificationGate
import org.avmedia.gshockapi.casio.NotificationSender
import org.avmedia.gshockapi.io.HandSetIOFunctional
import org.avmedia.gshockapi.io.MoveActivityLogCodec
import org.avmedia.gshockapi.io.MoveSettingCodecs
import org.avmedia.gshockapi.protocols.H5600Protocol
import org.avmedia.gshockapi.protocols.MoveProtocol
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class MoveProtocolAndCodecsTest {
    @After
    fun tearDown() {
        WatchInfo.reset()
        NotificationGate.reset()
        NotificationSender.holdTimeoutMs = 60_000L
        NotificationSender.holdPollMs = 50L
        NotificationSender.spacingMs = 2_000L
    }

    @Test
    fun moveModelsResolveProtocolStepsTideAndNotifications() {
        listOf("CASIO GBD-H1000", "CASIO GBD-100", "CASIO GBD-200", "CASIO GBD-300", "CASIO GDG-B100", "CASIO GSR-H1000").forEach { name ->
            val info = WatchInfo.infoFor(name)
            assertSame(name, MoveProtocol, info.protocol)
            assertTrue("$name step counter", info.hasStepCounter)
            assertTrue("$name app notifications", info.hasAppNotifications)
            // The GBD-200 basic settings frame is 12 bytes: no button-vibration byte.
            if (name == "CASIO GBD-200") {
                assertFalse("$name vibrate", info.vibrate)
                assertEquals("$name settings size", 12, info.settingsSize)
            } else {
                assertTrue("$name vibrate", info.vibrate)
            }
            assertFalse("$name tide", info.hasTide)
            assertTrue("$name move family", WatchInfo.isMoveFamily(name))
        }

        val gbx = WatchInfo.infoFor("CASIO GBX-100")
        assertSame(MoveProtocol, gbx.protocol)
        assertTrue(gbx.hasStepCounter)
        assertTrue(gbx.hasAppNotifications)
        assertTrue(gbx.hasTide)

        val gpr = WatchInfo.infoFor("CASIO GPR-H1000")
        assertSame(H5600Protocol, gpr.protocol)
        assertTrue(gpr.hasStepCounter)
        assertTrue(gpr.hasAppNotifications)
        assertTrue(gpr.alwaysConnected)

        val gba = WatchInfo.infoFor("CASIO GBA-900")
        assertSame(MoveProtocol, gba.protocol)
        assertTrue(gba.hasStepCounter)
        assertFalse(gba.hasAppNotifications)
    }

    @Test
    fun moveProtocolRoutesKeepAliveNotificationGateAndConditionMtu() {
        val handlers = MoveProtocol.dataReceivedHandlers
        assertTrue(ConnectionKeepAlive.CHECK in handlers)
        assertTrue(ConnectionKeepAlive.SETUP in handlers)
        assertTrue(0x3D in handlers)
        assertTrue(0x20 in handlers)
        assertTrue(0x28 in handlers)

        handlers[0x3D]?.invoke("0x3D 0x10")
        assertFalse(NotificationGate.allowed())
        handlers[0x3D]?.invoke("0x3D 0x00")
        assertTrue(NotificationGate.allowed())

        NotificationGate.onCondition("0x28 0x06 0x19 0x00 0x00 0xF7 0x00 0x00 0x00 0x00")
        assertEquals(243, NotificationGate.chunkSize())
    }

    @Test
    fun notificationSenderHoldsWhileBusyAndSendsOnceIdle() =
        runBlocking {
            val isBusy = AtomicBoolean(true)
            val written = mutableListOf<ByteArray>()
            val origBusy = NotificationSender.busy
            val origWriter = NotificationSender.writer
            try {
                NotificationSender.holdPollMs = 10L
                NotificationSender.holdTimeoutMs = 1_000L
                NotificationSender.spacingMs = 5L
                NotificationSender.busy = { isBusy.get() }
                NotificationSender.writer = { bytes ->
                    written += bytes
                    true
                }

                val deferred = NotificationSender.send(byteArrayOf(1, 2, 3, 4))
                delay(40)
                assertEquals(0, written.size)

                isBusy.set(false)
                val outcome = deferred.await()
                assertEquals(NotificationSender.Outcome.SENT, outcome)
                assertEquals(1, written.size)
            } finally {
                NotificationSender.busy = origBusy
                NotificationSender.writer = origWriter
            }
        }

    @Test
    fun notificationSenderTimesOutWhenHeldTooLong() =
        runBlocking {
            val origBusy = NotificationSender.busy
            val origWriter = NotificationSender.writer
            try {
                NotificationSender.holdPollMs = 5L
                NotificationSender.holdTimeoutMs = 30L
                NotificationSender.busy = { true }
                NotificationSender.writer = { true }
                assertEquals(NotificationSender.Outcome.HELD_TOO_LONG, NotificationSender.send(byteArrayOf(1, 2)).await())
            } finally {
                NotificationSender.busy = origBusy
                NotificationSender.writer = origWriter
            }
        }

    @Test
    fun moveActivityLogCodecParsesHeadersMasksAndBlocks() {
        val groupBytes = ByteArray(200) { 0xFF.toByte() }
        // Enable slots 0 and 2 (0 bit = enabled), mark slot 0 already transferred at offset 138
        groupBytes[0] = (0xFF and (1 shl 0).inv() and (1 shl 2).inv()).toByte()
        groupBytes[138] = (0xFF and (1 shl 0).inv()).toByte()

        val group = MoveActivityLogCodec.parseGroupHeader(groupBytes)!!
        assertEquals(listOf(0, 2), group.enabledSlots)
        assertEquals(listOf(2), group.pendingSlots)
        val mask = group.appTransMask(extraCompleted = listOf(2))
        assertEquals(0xFA.toByte(), mask[0])

        val actHeader = ByteArray(256)
        actHeader[0] = 0x00 // bit 1 == 0 -> hasGps = true
        actHeader[132] = 0x00
        actHeader[133] = 0x08 // 2048 bytes
        actHeader[149] = 0xEA.toByte()
        actHeader[150] = 0x07 // 2026 LE
        actHeader[151] = 12
        actHeader[152] = 10
        actHeader[153] = 8
        actHeader[154] = 30
        actHeader[155] = 45
        actHeader[163] = 0x00
        actHeader[164] = 0x10 // first addr = 0x1000
        val parsedAct = MoveActivityLogCodec.parseActivityHeader(2, actHeader)!!
        assertTrue(parsedAct.hasGps)
        assertEquals(2048L, parsedAct.totalLogSize)
        assertEquals(0x1000, parsedAct.firstLogAddress)
        assertEquals(2026, parsedAct.startUtc?.year)
        assertEquals(12, parsedAct.startUtc?.monthValue)

        // Activity block: used size LE16 at byte 1, next block LE32 at byte 6 (all 0xFF = none).
        val block = ByteArray(64)
        block[1] = 5
        block[2] = 0
        block[6] = 0xFF.toByte()
        block[7] = 0xFF.toByte()
        block[8] = 0xFF.toByte()
        block[9] = 0xFF.toByte()
        for (i in 0 until 5) block[16 + i] = (i + 10).toByte()
        val (payload, next) = MoveActivityLogCodec.parseBlock(block, isGpsBlock = false)
        assertArrayEquals(byteArrayOf(10, 11, 12, 13, 14), payload)
        assertNull(next)

        val req = MoveActivityLogCodec.startRequest(29, 0x46A000, 256)
        assertEquals(10, req.size)
        assertEquals(29, req[1].toInt())
    }

    @Test
    fun handSetAndMoveSettingCodecsEncodeAndDecodeAccurately() {
        val frame =
            HandSetIOFunctional.encodeCommands(
                listOf(HandSetIOFunctional.HandSetCommand(commandId = 1, motor = 2, counter = 0x010203)),
            )
        assertArrayEquals(byteArrayOf(0x1A, 4, 0x21, 0x03, 0x02, 0x01), frame)
        assertArrayEquals(byteArrayOf(0x1A, 4, 0x00, 0x00, 0x00, 0x00), HandSetIOFunctional.encodeReset())

        val ble = ByteArray(11) { if (it == 0) 0x11 else 0 }
        val updated =
            MoveSettingCodecs.withBleCallAlert(ble, 2)!!
                .let { MoveSettingCodecs.withBleMailAlert(it, 1)!! }
                .let { MoveSettingCodecs.withBleSnsAlert(it, 3)!! }
                .let { MoveSettingCodecs.withBleAlertVibration(it, 9)!! }
        val alerts = MoveSettingCodecs.parseBleAlertFlags(updated)!!
        assertEquals(2, alerts.call)
        assertEquals(1, alerts.mail)
        assertEquals(3, alerts.sns)
        assertEquals(9, alerts.vibration)

        assertNotNull(CommandTable.spec(0x1A))
        assertNotNull(CommandTable.spec(0x48))
        // Running distance: command 5, 1500 m little-endian, fixed tail.
        assertEquals(
            "4805 00C8 0014 0ADC 0534 0140 0101 00DC 05".replace(" ", ""),
            MoveSettingCodecs.encodeRunDistance(1500).joinToString("") { "%02X".format(it) },
        )
        assertNotNull(CommandTable.spec(0x4C))
        assertEquals(4, MoveSettingCodecs.parseSynchronousBuzzerType(byteArrayOf(0x4C, 0x01, 0x04)))
        assertArrayEquals(byteArrayOf(0x4C, 0x00, 0x02), MoveSettingCodecs.encodeSynchronousBuzzerStart(2))
        assertArrayEquals(byteArrayOf(0x4C, 0x02, 0x04), MoveSettingCodecs.encodeSynchronousBuzzerStop(4))

        val fullBle = ByteArray(15) { if (it == 0) 0x11 else 0 }
        val connModified =
            MoveSettingCodecs.withBleAutoReconnectEnabled(fullBle, true)!!
                .let { MoveSettingCodecs.withBleAutoReconnectTime(it, 14, 35)!! }
                .let { MoveSettingCodecs.withBleConnectingPeriod(it, 12)!! }
                .let { MoveSettingCodecs.withBleHighPerformanceMode(it, true)!! }
        val parsedConn = MoveSettingCodecs.parseBleConnectionSettings(connModified)!!
        assertTrue(parsedConn.autoReconnectEnabled)
        assertEquals(14, parsedConn.reconnectHour)
        assertEquals(35, parsedConn.reconnectMinute)
        assertEquals(12, parsedConn.connectingPeriod)
        assertTrue(parsedConn.highPerformanceMode)

        val disabledConn =
            MoveSettingCodecs.withBleAutoReconnectEnabled(connModified, false)!!
                .let { MoveSettingCodecs.withBleHighPerformanceMode(it, false)!! }
        val parsedDisabled = MoveSettingCodecs.parseBleConnectionSettings(disabledConn)!!
        assertFalse(parsedDisabled.autoReconnectEnabled)
        assertFalse(parsedDisabled.highPerformanceMode)
    }
}
