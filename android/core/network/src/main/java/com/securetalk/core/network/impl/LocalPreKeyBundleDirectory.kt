package com.securetalk.core.network.impl

import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.security.session.PreKeyBundleDirectory
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.UUID

/**
 * OFFLINE [PreKeyBundleDirectory]: fetches a peer's published PUBLIC prekey bundle
 * through the local host relay (`keys.bundle.request` / `keys.bundle.offer`).
 *
 * This closes the root cause of "offline: connected but no audio": the sender-key
 * distributor needs pairwise X3DH sessions with every member, and every previous
 * path asked the ONLINE REST directory, which cannot answer without internet —
 * so no session was ever created, no sender key was ever handed out and every
 * media packet failed decryption on the far side. Here the bundle round-trips
 * over the same WS socket the channel already runs on.
 *
 * Constructed by the app's NetworkModule (this module has no DI annotations).
 */
class LocalPreKeyBundleDirectory(
    private val transport: CommunicationTransport,
) : PreKeyBundleDirectory {

    override suspend fun bundleFor(deviceId: DeviceId): Result<PreKeyBundleData?> {
        // NO state pre-check here. The previous gate compared against a *latched*
        // merged state which could still read DISCONNECTED long after the socket
        // was up (the merged flow only updated on mode-active transitions), so
        // every lookup bailed out with "local transport not connected" while the
        // session log simultaneously showed CONNECTED. That single line is what
        // kept sender keys from ever being distributed -> total silence.
        // Sending is the real test: it fails fast if the socket is gone.
        if (transport.state.value != com.securetalk.core.common.model.TransportState.CONNECTED) {
            DiagLog.w(
                TAG,
                "bundleFor ${deviceId.value.take(8)}: state reports " +
                    "${transport.state.value} — trying anyway (state can lag)",
            )
        }
        val requestId = UUID.randomUUID().toString()
        // Subscribe BEFORE sending. `transport.events` is a SharedFlow with
        // replay=0: the local host answers a bundle request over loopback in
        // well under a millisecond, so starting `first {}` after `send()` could
        // miss the BundleOffer entirely and time out after 4 s — no prekey
        // bundle -> 0 pairwise sessions -> 0 sender-key envelopes -> silence.
        return coroutineScope {
            val waiter = async(start = CoroutineStart.UNDISPATCHED) {
                withTimeoutOrNull(OFFER_TIMEOUT_MS) {
                    transport.events.first { event ->
                        event is WsEvent.BundleOffer && event.requestId == requestId
                    }
                } as? WsEvent.BundleOffer
            }
            val sent = transport.send(WsCommand.BundleRequest(requestId, deviceId))
            if (sent.isFailure) {
                waiter.cancel()
                DiagLog.e(TAG, "bundleFor ${deviceId.value.take(8)}: request send failed")
                return@coroutineScope Result.failure(
                    IllegalStateException("Bundle request failed: ${sent.exceptionOrNull()?.message}"),
                )
            }
            val offer = waiter.await()
            if (offer == null) {
                DiagLog.e(TAG, "bundleFor ${deviceId.value.take(8)}: TIMEOUT after ${OFFER_TIMEOUT_MS}ms")
                return@coroutineScope Result.failure(
                    IllegalStateException("No bundle offer for $deviceId within ${OFFER_TIMEOUT_MS} ms"),
                )
            }
            if (!offer.found || offer.bundle == null) {
                DiagLog.e(TAG, "bundleFor ${deviceId.value.take(8)}: host says NOT PUBLISHED")
                return@coroutineScope Result.failure(
                    IllegalStateException("Peer $deviceId has not published a prekey bundle"),
                )
            }
            DiagLog.i(TAG, "bundleFor ${deviceId.value.take(8)}: OK")
            Result.success(offer.bundle)
        }
    }

    private companion object {
        const val TAG = "Bundle"
        const val OFFER_TIMEOUT_MS = 4_000L
    }
}
