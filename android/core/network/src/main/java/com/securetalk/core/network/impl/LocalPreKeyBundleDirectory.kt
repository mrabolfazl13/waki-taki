package com.securetalk.core.network.impl

import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.security.session.PreKeyBundleDirectory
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
        if (transport.state.value != com.securetalk.core.common.model.TransportState.CONNECTED) {
            return Result.failure(IllegalStateException("Local transport not connected"))
        }
        val requestId = UUID.randomUUID().toString()
        val sent = transport.send(WsCommand.BundleRequest(requestId, deviceId))
        if (sent.isFailure) {
            return Result.failure(IllegalStateException("Bundle request failed: ${sent.exceptionOrNull()?.message}"))
        }
        val offer = withTimeoutOrNull(OFFER_TIMEOUT_MS) {
            transport.events.first { event ->
                event is WsEvent.BundleOffer && event.requestId == requestId
            }
        } as? WsEvent.BundleOffer
            ?: return Result.failure(IllegalStateException("No bundle offer for $deviceId within ${OFFER_TIMEOUT_MS} ms"))
        if (!offer.found || offer.bundle == null) {
            return Result.failure(IllegalStateException("Peer $deviceId has not published a prekey bundle"))
        }
        return Result.success(offer.bundle)
    }

    private companion object {
        const val OFFER_TIMEOUT_MS = 4_000L
    }
}
