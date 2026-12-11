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
     * Reads today's step count from a GBD-200 style Move watch. The watch answers a `00 11 00 00 00` request
     * on the bulk channel, every byte XOR 0xFF: length(2) year month day hour minute steps(4, LE) kcal(2, LE) ...;
     * the answer is length + 2 bytes and may span several notifications.
     * Verified against a GBD-200 whose display showed 571 steps. Returns unavailable() on a timeout.
     */
    suspend fun requestStepCount(): org.avmedia.gshockapi.model.StepCounterData =
        transferMutex.withLock {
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
        Timber.i("MoveStepCount: ${reply.steps} steps, ${reply.kcal} kcal at ${reply.timestamp} (${decoded.size} bytes)")
        return org.avmedia.gshockapi.model.StepCounterData(
            timestamp = reply.timestamp,
            hourlySteps = emptyList(),
            dailyHistory = emptyList(),
            currentDaySteps = reply.steps,
            watchKcal = reply.kcal,
            raw = decoded,
        )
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
