package org.avmedia.gshockapi.io

import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import org.avmedia.gshockapi.ble.GetSetMode
import org.avmedia.gshockapi.utils.Utils
import timber.log.Timber

/**
 * Data request + bulk transfers of a Move watch: today's steps (category 17) and the activity logs
 * (categories 28..32, see [MoveLogTransfer]). Holds [isActive] while running so
 * [org.avmedia.gshockapi.casio.NotificationSender] holds outgoing phone notification texts until the transfer finishes.
 */
@RequiresApi(Build.VERSION_CODES.O)
object MoveActivityLogIO {
    private const val DRSP_START: Byte = 0x00
    private const val DRSP_END_TRANSACTION: Byte = 0x04

    private val transferMutex = Mutex()

    @Volatile var isActive: Boolean = false
        private set

    /** Why the last log read stopped early; null when it finished. */
    @Volatile var lastError: String? = null
        private set

    @Volatile private var inbox: Channel<WorkoutMsg>? = null

    private val link =
        object : WorkoutLink {
            override fun drsp(data: ByteArray) = IO.writeCmd(GetSetMode.DATA_REQUEST, data)

            override fun bulk(data: ByteArray) = IO.writeCmd(GetSetMode.CONVOY, data)
        }

    fun channelOf(hex: String): H5600Channel = H5600WorkoutIO.channelOf(hex)

    private class StepWait {
        val assembler = MoveActivityLogCodec.StepReplyAssembler()
        val done = CompletableDeferred<ByteArray>()
    }

    @Volatile private var stepWait: StepWait? = null

    /**
     * The watch said `3D 01` (main menu entered, also ~3 s after every connection setup): it has reset its data request
     * and bulk channels, and the next steps or workout read fails or answers late unless the phone sets them up again.
     * The way that works: notifications of both channels off and on, one steps read (with its end), off and on again.
     * Skipped while a transfer runs (it holds [transferMutex]).
     */
    suspend fun mainMenuResync() {
        if (transferMutex.isLocked) return
        Timber.i("MoveResync: main menu entered, setting the data channels up again")
        resubscribeDataChannels()
        requestStepCount()
        resubscribeDataChannels()
    }

    private suspend fun resubscribeDataChannels() {
        org.avmedia.gshockapi.ble.Connection.resubscribe(GetSetMode.DATA_REQUEST)
        org.avmedia.gshockapi.ble.Connection.resubscribe(GetSetMode.CONVOY)
    }

    /**
     * Reads today's step count from a GBD-200 style Move watch. The watch answers a `00 11 00 00 00` request
     * on the bulk channel, every byte XOR 0xFF: length(2) year month day hour minute steps(4, LE) kcal(2, LE) ...;
     * the answer is length + 2 bytes and may span several notifications.
     * Verified against a GBD-200 whose display showed 571 steps. Returns unavailable() on a timeout.
     */
    /** The last step answer and when it came; callers queued behind one read get it instead of a second transfer. */
    @Volatile private var lastSteps: Pair<Long, org.avmedia.gshockapi.model.StepCounterData>? = null

    /** How long a step answer is handed to further callers (the watch drops the hours it sent, and refused a second start). */
    private const val STEP_REUSE_MS = 15_000L

    suspend fun requestStepCount(): org.avmedia.gshockapi.model.StepCounterData =
        transferMutex.withLock {
            lastSteps?.let { (at, steps) -> if (System.currentTimeMillis() - at < STEP_REUSE_MS) return@withLock steps }
            readStepCount().also { if (it.currentDaySteps != null) lastSteps = System.currentTimeMillis() to it }
        }

    private suspend fun readStepCount(): org.avmedia.gshockapi.model.StepCounterData =
        run {
            WatchExchange.awaitNoSettingsExchange()
            WatchExchange.awaitSettledAfterTransfer()
            WatchExchange.mutex.withLock {
                val wait = StepWait()
                stepWait = wait
                isActive = true
                try {
                    IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_START, 0x11, 0x00, 0x00, 0x00))
                    // Short of the announced length after the wait: the first frame alone still holds today's values.
                    val decoded =
                        withTimeoutOrNull(10_000L) { wait.done.await() }
                            ?: synchronized(wait) { wait.assembler.result() }.takeIf { it.size >= 11 }
                    if (decoded == null) {
                        Timber.w("MoveStepCount: timed out")
                        return@withLock org.avmedia.gshockapi.model.StepCounterData.unavailable()
                    }
                    IO.writeCmd(GetSetMode.DATA_REQUEST, byteArrayOf(DRSP_END_TRANSACTION, 0x11, 0x00, 0x00, 0x00))
                    stepCountOf(decoded) ?: org.avmedia.gshockapi.model.StepCounterData.unavailable()
                } finally {
                    stepWait = null
                    isActive = false
                    WatchExchange.onTransferEnded()
                }
            }
        }

    /** [decoded] = the whole answer, inverted back (see [MoveActivityLogCodec.StepReplyAssembler]). */
    internal fun stepCountOf(decoded: ByteArray): org.avmedia.gshockapi.model.StepCounterData? {
        val reply = MoveActivityLogCodec.parseStepReply(decoded) ?: return null
        // The watch keeps its clock in UTC: everything is moved to the phone's zone here.
        val zone = java.time.ZoneId.systemDefault()
        val local = { utc: java.time.LocalDateTime -> utc.atOffset(java.time.ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime() }
        val now = reply.timestamp?.let(local)
        val past = MoveActivityLogCodec.parseHourlyHistory(decoded)
            .map { org.avmedia.gshockapi.model.HourSteps(local(it.startUtc), it.steps, it.kcal) }
        Timber.i("MoveStepCount: ${reply.steps} steps, ${reply.kcal} kcal at $now, ${past.size} past hours (${decoded.size} bytes)")
        return org.avmedia.gshockapi.model.StepCounterData(
            timestamp = now,
            hourlySteps = emptyList(),
            dailyHistory = emptyList(),
            currentDaySteps = reply.steps,
            watchKcal = reply.kcal,
            hourlyByHour = now?.let { todayByHour(it, reply.steps, past) } ?: emptyList(),
            raw = decoded,
            pastHours = past,
        )
    }

    /** Today's 24 hour slots: the finished hours of today, and the rest of the day's total in the current hour. */
    internal fun todayByHour(
        now: java.time.LocalDateTime,
        totalToday: Int,
        past: List<org.avmedia.gshockapi.model.HourSteps>,
    ): List<Int?> {
        val slots = MutableList<Int?>(24) { null }
        past.filter { it.start.toLocalDate() == now.toLocalDate() }.forEach { slots[it.start.hour] = (slots[it.start.hour] ?: 0) + it.steps }
        val rest = totalToday - slots.sumOf { it ?: 0 }
        if (rest > 0) slots[now.hour] = (slots[now.hour] ?: 0) + rest
        return slots
    }

    /**
     * Reads the new activity logs (data and lap bytes) of a connected Move watch, see [MoveLogTransfer].
     * Returns what was read; [lastError] says why a read stopped early. Nothing is marked as read on the watch.
     */
    suspend fun requestPending(): List<MoveActivityLogCodec.ActivityRecord> =
        transferMutex.withLock {
            WatchExchange.awaitNoSettingsExchange()
            WatchExchange.awaitSettledAfterTransfer()
            WatchExchange.mutex.withLock {
                val channel = Channel<WorkoutMsg>(Channel.UNLIMITED)
                inbox = channel
                isActive = true
                try {
                    val result = MoveLogTransfer(link = link, inbox = channel, log = { Timber.i(it) }).run()
                    lastError = result.error
                    result.error?.let { Timber.w("Move logs stopped: $it") }
                    result.records
                } finally {
                    inbox = null
                    isActive = false
                    WatchExchange.onTransferEnded()
                }
            }
        }

    private fun bytesOf(hex: String): ByteArray = Utils.byteArrayOfIntArray(Utils.toIntArray(hex).toIntArray())

    fun onDrsp(hex: String) {
        inbox?.trySend(WorkoutMsg(H5600Channel.DRSP, bytesOf(hex)))
    }

    fun onConvoy(hex: String) {
        stepWait?.let {
            synchronized(it) { if (it.assembler.feed(bytesOf(hex))) it.done.complete(it.assembler.result()) }
            return
        }
        inbox?.trySend(WorkoutMsg(H5600Channel.CONVOY, bytesOf(hex)))
    }
}
