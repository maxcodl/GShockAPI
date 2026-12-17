package org.avmedia.gshockapi.casio

import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The `0x39` exchange around a phone-started time update, with 0x28 / 0x1D frames read from a GBD-200 on 2026-12-17. */
class TimeManagerSessionTest {
    private fun frame(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private val allowed = frame(0x28, 0x06, 0x1E, 0x00, 0x00, 0xBA, 0x01, 0x00, 0x00)
    private val keepsWatchChange = frame(0x28, 0x06, 0x1F, 0x00, 0x00, 0xBA, 0x01, 0x00, 0x05)

    @Test
    fun conditionByte8Bit2BlocksTheUpdate() {
        assertTrue(TimeManagerSession.updateAllowed(allowed))
        assertFalse(TimeManagerSession.updateAllowed(keepsWatchChange))
        assertTrue(TimeManagerSession.updateAllowed(null))
    }

    @Test
    fun homeCityNumberIsBytes5And6() {
        assertEquals(0x0052, TimeManagerSession.homeCityNo(frame(0x1D, 0x00, 0x01, 0x02, 0x03, 0x52, 0x00, 0x05, 0x00)))
        assertEquals(0x7643, TimeManagerSession.homeCityNo(frame(0x1D, 0x00, 0x01, 0x02, 0x03, 0x43, 0x76, 0x05, 0x00)))
        assertNull(TimeManagerSession.homeCityNo(frame(0x1E, 0x00, 0x43, 0x76, 0x16, 0x04, 0x00)))
    }

    /** Starts a run whose `0x39` read is answered with [first]; returns the values the phone wrote and whether it wrote the frames. */
    private fun runWith(
        first: Int?,
        condition: ByteArray,
        afterFirst: suspend () -> Unit = {},
    ): Triple<Boolean, List<Int>, Boolean> = runBlocking {
        val sent = mutableListOf<Int>()
        var written = false
        var asked = false
        val run = async {
            TimeManagerSession.run(requestValue = { asked = true }, send = { sent += it }, readCondition = { condition }, timeoutMs = 500) {
                written = true
            }
        }
        while (!asked) delay(5)
        first?.let { TimeManagerSession.onWatchValue(it) }
        afterFirst()
        Triple(run.await(), sent.toList(), written)
    }

    @Test
    fun value00AnsweredWith03AndFramesFollowTheWatchs02() {
        val (ok, sent, written) =
            runWith(0x00, allowed) {
                delay(50)
                TimeManagerSession.onWatchValue(0x02)
            }
        assertTrue(ok)
        assertTrue(written)
        assertEquals(listOf(0x03), sent) // never 39 06
    }

    @Test
    fun value00WithWatchKeepingItsChangeGets05() {
        val (ok, sent, written) = runWith(0x00, keepsWatchChange)
        assertFalse(ok)
        assertFalse(written)
        assertEquals(listOf(0x05), sent)
    }

    @Test
    fun value04IsAnswered04ThenWrittenUnlessTheWatchKeepsItsChange() {
        assertEquals(Triple(true, listOf(0x04), true), runWith(0x04, allowed))
        assertEquals(Triple(false, listOf(0x04), false), runWith(0x04, keepsWatchChange))
    }

    @Test
    fun value02WritesAtOnce() {
        assertEquals(Triple(true, emptyList<Int>(), true), runWith(0x02, allowed))
    }

    @Test
    fun abortOrNoAnswerWritesNothing() {
        assertEquals(Triple(false, listOf(0x03), false), runWith(0x00, allowed) { TimeManagerSession.onWatchValue(0x05) })
        assertEquals(Triple(false, emptyList<Int>(), false), runWith(null, allowed))
        assertFalse(TimeManagerSession.onWatchValue(0x04)) // over: back to the connection setup
    }
}
