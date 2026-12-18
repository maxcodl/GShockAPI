package org.avmedia.gshockapi.io

import CachedIO
import android.content.Context
import android.os.Build
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withTimeoutOrNull
import org.avmedia.gshockapi.EventAction
import org.avmedia.gshockapi.ProgressEvents
import org.avmedia.gshockapi.ble.Connection
import org.avmedia.gshockapi.utils.WatchDataListener
import timber.log.Timber

// ============================================================================
// Pure Functional Core: Connection State Utilities
// ============================================================================

/**
 * Pure functional core for connection state evaluation.
 *
 * All methods are pure: no mutable state, no side effects.
 * Handles connection status checks and response generation.
 */
@RequiresApi(Build.VERSION_CODES.O)
object WaitForConnectionIOFunctional {
    /**
     * Pure validator: Determines if connection is already established.
     *
     * Returns success response if connected, otherwise indicates waiting state.
     * No side effects - pure evaluation using Connection state.
     */

    fun checkConnectionAlreadyEstablished(): String? = if (Connection.isConnected()) "OK" else null

    /**
     * Pure validator: Determines if connection attempt is already in progress.
     *
     * Returns true if Connection is already connecting to avoid duplicate attempts.
     * No side effects - pure state check.
     */
    fun isConnectionAlreadyInProgress(): Boolean = Connection.isConnecting()

    /**
     * Pure builder: Creates success response.
     *
     * No side effects - returns constant value.
     */
    fun getSuccessResponse(): String = "OK"
}

@RequiresApi(Build.VERSION_CODES.O)
object WaitForConnectionIO {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private data class State(
        val deferredResult: CompletableDeferred<String>? = null,
    )

    private var state = State()

    suspend fun request(
        context: Context,
        deviceId: String?,
    ): String = waitForConnection(context, deviceId)

    private suspend fun waitForConnection(
        context: Context,
        deviceId: String?,
    ): String {
        WaitForConnectionIOFunctional.checkConnectionAlreadyEstablished()?.let { return it }

        val deferred = CompletableDeferred<String>()
        synchronized(this) {
            state = state.copy(deferredResult = deferred)
        }

        setupConnectionListener() // MUST be before startConnection to avoid race

        if (!WaitForConnectionIOFunctional.isConnectionAlreadyInProgress()) {
            WatchDataListener.init()
            Connection.startConnection(context, deviceId)
        }
        // If already connecting, just fall through and wait for the event

        try {
            withTimeoutOrNull(CONNECTION_TIMEOUT_MS) { deferred.await() }?.let { return it }
            // The link came up near the end of the wait and its setup is still running: let the setup finish.
            if (Connection.isConnected()) {
                Timber.i("Wait for the watch ended while its link is being set up: waiting up to $SETUP_GRACE_MS ms more")
                withTimeoutOrNull(SETUP_GRACE_MS) { deferred.await() }?.let { return it }
            }
            Timber.e("Timed out waiting for GATT connection setup")
            Connection.breakWait()
            throw IllegalStateException("Timed out waiting for watch connection")
        } finally {
            synchronized(this) {
                if (state.deferredResult === deferred) {
                    state = state.copy(deferredResult = null)
                }
            }
        }
    }

    private fun setupConnectionListener() {
        val eventActions =
            arrayOf(
                EventAction("ConnectionSetupComplete") {
                    CachedIO.clearCache()
                    completeCurrentWait(WaitForConnectionIOFunctional.getSuccessResponse())
                },
                EventAction("ApiError") {
                    val message =
                        ProgressEvents.getPayload("ApiError")?.toString()
                            ?: "An error occurred while connecting to the watch"
                    completeCurrentWait(error = IllegalStateException(message))
                },
                // Only the end of the attempt now running ends the wait: the late end of an earlier link of the watch,
                // or of an attempt already let go, does not.
                EventAction(org.avmedia.gshockapi.ble.ConnectionEnds.ATTEMPT_ENDED) {
                    completeCurrentWait(error = IllegalStateException("The connection ended before its setup completed"))
                },
            )
        ProgressEvents.subscriber.runEventActions(this.javaClass.name, eventActions)
    }

    private fun completeCurrentWait(
        result: String? = null,
        error: Throwable? = null,
    ) {
        val deferred =
            synchronized(this) {
                state.deferredResult.also { state = state.copy(deferredResult = null) }
            } ?: return

        if (error == null) {
            deferred.complete(result ?: WaitForConnectionIOFunctional.getSuccessResponse())
        } else {
            deferred.completeExceptionally(error)
        }
    }

    // Covers Nordic BleManager's 30 s direct-connect phase plus a full 20-30 s passive autoConnect advert cycle.
    private const val CONNECTION_TIMEOUT_MS = 75_000L

    /** Extra wait when the link is up but its setup (services, MTU, notifications) has not finished at the timeout. */
    private const val SETUP_GRACE_MS = 20_000L
}
