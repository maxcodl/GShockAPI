package org.avmedia.gshockapi.log

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.casio.CasioConstants
import org.avmedia.gshockapi.casio.MessageDispatcher
import org.avmedia.gshockapi.casio.WatchChannel
import org.avmedia.gshockapi.casio.WatchQueue
import org.avmedia.gshockapi.casio.WatchTransport
import org.avmedia.gshockapi.io.ButtonPressedIO
import org.avmedia.gshockapi.io.RunActionsIO
import org.avmedia.gshockapi.io.RunActionsIOFunctional
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WatchTrafficLogTest {
    @Before
    fun setUp() {
        WatchTrafficLog.clear()
        WatchTrafficLog.developerLoggingEnabled = false
    }

    @Test
    fun recordsButtonPressSuccessAndParseFailure() {
        val findPhoneFrame = "0x10 07 7A 29 33 A1 C6 7F 02 03 0F FF FF FF FF 24 00 00 00"
        ButtonPressedIO.onReceived(findPhoneFrame)
        ButtonPressedIO.onReceived("0x10 01")

        val entries = WatchTrafficLog.entries.value
        assertEquals(2, entries.size)
        assertEquals(WatchTrafficLog.Direction.BUTTON, entries[0].direction)
        assertEquals(true, entries[0].success)
        assertTrue(entries[0].label.contains("FIND_PHONE"))

        assertEquals(WatchTrafficLog.Direction.BUTTON, entries[1].direction)
        assertEquals(false, entries[1].success)
        assertTrue(entries[1].label.contains("parse failed"))
    }

    @Test
    fun theMoveWatchPhoneFinderFramesAreFindPhoneRequests() {
        WatchInfo.setModelForTest("CASIO GBD-200")

        assertEquals(true, RunActionsIOFunctional.findPhoneRequest("0x0A 02"))
        assertEquals(false, RunActionsIOFunctional.findPhoneRequest("0x0A 00"))
        assertEquals(null, RunActionsIOFunctional.findPhoneRequest("0x0A 01"))
        assertEquals(null, RunActionsIOFunctional.findPhoneRequest("0x28 06"))
    }

    @Test
    fun aWatchOutsideTheMoveFamilyIgnores0x0AWhenNotAlwaysConnected() {
        WatchInfo.setModelForTest("CASIO GW-B5600")
        RunActionsIO.onReceived("0x0A 02")

        val entries = WatchTrafficLog.entries.value
        assertEquals(1, entries.size)
        assertEquals(WatchTrafficLog.Direction.BUTTON, entries[0].direction)
        assertEquals(false, entries[0].success)
        assertEquals(0x0A, entries[0].code)
    }

    @Test
    fun recordsTxSuccessFailureAndReadReplyOutcome() =
        runBlocking {
            val queue =
                WatchQueue(
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    transport =
                        WatchTransport { channel, frame ->
                            if (channel == WatchChannel.READ_REQUEST && frame[0] == 0x28.toByte()) {
                                true
                            } else {
                                false
                            }
                        },
                    readTimeoutMs = 50L,
                )

            // Failed write
            val writeFail = queue.enqueue(GetSetMode.SET, byteArrayOf(0x09, 0x01)).await()
            assertFalse(writeFail.ok)

            // Timed-out read request (TX succeeds, RX times out)
            val readTimeout = queue.enqueue(GetSetMode.GET, byteArrayOf(0x28)).await()
            assertFalse(readTimeout.ok)

            val entries = WatchTrafficLog.entries.value
            val txEntries = entries.filter { it.direction == WatchTrafficLog.Direction.TX }
            val rxEntries = entries.filter { it.direction == WatchTrafficLog.Direction.RX }

            assertEquals(2, txEntries.size)
            assertEquals(false, txEntries[0].success)
            assertEquals(true, txEntries[1].success)

            assertEquals(1, rxEntries.size)
            assertEquals(false, rxEntries[0].success)
        }

    @Test
    fun recordsReadReplySuccessWhenNotificationMatches() =
        runBlocking {
            lateinit var q: WatchQueue
            q =
                WatchQueue(
                    scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
                    transport =
                        WatchTransport { _, _ ->
                            q.onNotification(
                                CasioConstants.CASIO_ALL_FEATURES_CHARACTERISTIC_UUID,
                                byteArrayOf(0x23, 0x43, 0x41, 0x53),
                            )
                            true
                        },
                    readTimeoutMs = 500L,
                )

            val outcome = q.enqueue(GetSetMode.GET, byteArrayOf(0x23)).await()
            assertTrue(outcome.ok)

            val rx = WatchTrafficLog.entries.value.last { it.direction == WatchTrafficLog.Direction.RX }
            assertEquals(true, rx.success)
            assertEquals(0x23, rx.code)
        }

    @Test
    fun recordsUnhandledOpcodeAsFailedRx() {
        MessageDispatcher.onReceived("0x7E 01 02")
        val rx = WatchTrafficLog.entries.value.last()
        assertEquals(WatchTrafficLog.Direction.RX, rx.direction)
        assertEquals(false, rx.success)
        assertTrue(rx.detail.contains("No handler"))
    }
}
