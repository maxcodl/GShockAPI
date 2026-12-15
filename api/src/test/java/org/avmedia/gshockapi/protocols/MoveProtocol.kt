package org.avmedia.gshockapi.protocols

import android.os.Build
import androidx.annotation.RequiresApi
import org.avmedia.gshockapi.WatchInfo
import org.avmedia.gshockapi.io.H5600Channel
import org.avmedia.gshockapi.io.MoveActivityLogIO
import org.avmedia.gshockapi.io.TideTransferIO
import kotlinx.coroutines.launch

/**
 * Protocol for G-SQUAD / Move watches (GBD-H1000, GBD-100, GBX-100, GBD-200, GBD-300, GDG-B100,
 * GSR-H1000, GBA-900/950).
 *
 * Combines standard settings/step-counter handling with All-Features connection setup, keep-alive
 * (`0x49`/`0x47`), notification gate (`0x3D`), raw feature settings, and DRSP/Convoy routing for
 * Tide (`GBX-100`) and Activity/GPS logs.
 */
@RequiresApi(Build.VERSION_CODES.O)
object MoveProtocol : StandardProtocol() {
    override fun extractKey(data: String): Int? {
        val first = super.extractKey(data)
        if (first != null && first in AllFeaturesRouting.UNSOLICITED_ALWAYS) return first
        if (TideTransferIO.isActive || MoveActivityLogIO.isActive) {
            val channel = TideTransferIO.channelOf(data)
            return if (channel == H5600Channel.STATUS) first else channel.key
        }
        return first
    }

    private val resyncScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO)

    /** `3D 01 ...` from the watch (not our own read's answer `3D 30 ...`). */
    internal fun isMainMenu(hex: String): Boolean {
        val b = org.avmedia.gshockapi.casio.WatchLink.parseHex(hex)
        return b.size >= 2 && (b[0].toInt() and 0xFF) == 0x3D && (b[1].toInt() and 0xFF) == 0x01
    }

    // The GBD-200 family answers the step request with an inverted Convoy packet the standard reader cannot parse.
    override suspend fun getStepCount(peek: Boolean): org.avmedia.gshockapi.model.StepCounterData =
        if (WatchInfo.model == WatchInfo.WatchModel.GBD_200) MoveActivityLogIO.requestStepCount()
        else super.getStepCount(peek)

    override val dataReceivedHandlers: Map<Int, (String) -> Unit>
        get() =
            AllFeaturesRouting.wrapHandlers(
                super.dataReceivedHandlers,
                AllFeaturesRouting.commonFeatureHandlers() +
                    mapOf(
                        // `3D 01` = main menu entered: the GBD-200 resets its data channels, set them up again.
                        0x3D to { d: String ->
                            org.avmedia.gshockapi.casio.NotificationGate.onManager(d)
                            if (WatchInfo.model == WatchInfo.WatchModel.GBD_200 && isMainMenu(d)) {
                                resyncScope.launch { runCatching { MoveActivityLogIO.mainMenuResync() } }
                            }
                        },
                        H5600Channel.DRSP.key to { d: String ->
                            if (TideTransferIO.isActive) {
                                TideTransferIO.onDrsp(d)
                            } else if (MoveActivityLogIO.isActive) {
                                MoveActivityLogIO.onDrsp(d)
                            }
                        },
                        H5600Channel.CONVOY.key to { d: String ->
                            if (TideTransferIO.isActive) {
                                TideTransferIO.onConvoy(d)
                            } else if (MoveActivityLogIO.isActive) {
                                MoveActivityLogIO.onConvoy(d)
                            }
                        },
                    ),
            )
}
