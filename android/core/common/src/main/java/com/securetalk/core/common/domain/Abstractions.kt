package com.securetalk.core.common.domain

import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.EncodedFrame
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.InvitePayload
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.Member
import com.securetalk.core.common.model.PresenceState
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.common.model.TransportState
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Mode-agnostic abstractions (ARCHITECTURE §2.3). Both OnlineTransport and
 * LocalTransport implement these; UI and audio layers depend only on interfaces.
 */

/** WebSocket/REST communication with either the backend or the local host. */
interface CommunicationTransport {
    val events: SharedFlow<WsEvent>
    val state: StateFlow<TransportState>

    /** Establishes the session (auth + WS). Never reuses expired security state — §3.4. */
    suspend fun connect(): Result<Unit>
    suspend fun disconnect()
    suspend fun send(command: WsCommand): Result<Unit>

    /** Sends an encrypted media packet as a binary WS frame (media.send). */
    suspend fun sendMedia(packet: MediaPacket)

    /**
     * Routes a pairwise-encrypted key envelope. Online mode uses the REST
     * `keys/distribute` endpoint; local mode uses the WS relay — both must be
     * opaque to the relay (host cannot decrypt; §2.2).
     */
    suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit>

    suspend fun setActiveChannel(channelId: ChannelId?)

    /**
     * Identity presented to an offline host when asking to join. No-op for the
     * online transport; the mode-aware transport forwards it to the local one.
     */
    fun setJoinIdentity(displayName: String, channelName: String) = Unit
}

/** Capture/playback of audio, independent of codec and transport. */
interface AudioEngine {
    /**
     * Hot flow of captured, ENCODED frames; active between startCapture/stopCapture.
     *
     * The payload is already Opus/AAC-LC. Encoding is the engine's job because it
     * owns the codec instance and because the receiver symmetrically
     * [submitEncoded]s every payload into [AudioCodec.decode].
     */
    val captureFrames: Flow<EncodedFrame>
    val route: StateFlow<AudioRoute>
    val routeOptions: StateFlow<List<AudioRoute>>

    suspend fun startCapture(): Result<Unit>
    suspend fun stopCapture()

    /**
     * Starts opening the mic and buffering recent frames in memory ONLY (never
     * emits to [captureFrames]) so that floor.granted -> first packet has zero
     * AudioRecord startup gap. Auto-stops after a short timeout for privacy.
     */
    fun prewarmCapture() {}

    /** Stops an unconsumed pre-warm (user released early or grant denied). */
    fun cancelPrewarm() {}
    suspend fun startPlayback(channelId: ChannelId)
    suspend fun stopPlayback()

    /**
     * Submits an encoded (post-decrypt) frame into the playback jitter buffer.
     * The engine handles jitter buffering, decoding and packet-loss concealment.
     */
    fun submitEncoded(channelId: ChannelId, encodedPayload: ByteArray, plc: Boolean = false)

    suspend fun setRoute(route: AudioRoute)

    /** Releases all AudioRecord/AudioTrack resources (call on onDispose/onStop). */
    fun release()
}

/**
 * Pairwise double-ratchet-lite sessions used for sender-key distribution
 * (ARCHITECTURE §3.2). Sessions are per peer device.
 */
interface SecureSessionManager {
    /** Establishes (or re-establishes) a session using the remote prekey bundle. */
    suspend fun ensureSession(peer: DeviceId, remoteBundle: PreKeyBundleData?): Result<Unit>

    suspend fun encryptForPeer(peer: DeviceId, plaintext: ByteArray, aad: ByteArray): Result<ByteArray>
    suspend fun decryptFromPeer(peer: DeviceId, ciphertext: ByteArray, aad: ByteArray): Result<ByteArray>

    /** Drops session state — transport switches and expiry always re-establish (§3.4, §8). */
    suspend fun resetSession(peer: DeviceId)
    suspend fun resetAll()
}

/**
 * Sender-key group media scheme (ARCHITECTURE §3.3): sender key generation,
 * pairwise distribution, per-packet AES-256-GCM, epoch rotation on membership change.
 */
interface GroupKeyManager {
    /** Ensures this device has a sender key for [channelId] at the current epoch, distributed to [members]. */
    suspend fun ensureSenderKey(channelId: ChannelId, members: List<DeviceId>): Result<Unit>

    /** Rotates the epoch (membership change). Returns the new epoch. */
    suspend fun rotateEpoch(channelId: ChannelId): Result<Long>

    /**
     * Aligns the local sender-key epoch with the authoritative server/host epoch.
     * Never downgrades: advancing the epoch zeroes old sender/peer keys and replay
     * windows so removed members and captured ciphertext lose access. Lightweight
     * test doubles that do not model epochs can keep the default no-op.
     */
    suspend fun syncEpoch(channelId: ChannelId, epoch: Long): Result<Unit> = Result.success(Unit)

    suspend fun encryptMedia(channelId: ChannelId, plaintextFrame: ByteArray): Result<MediaPacket>

    /** Decrypts and validates epoch + replay window; rejects stale epochs and revoked senders. */
    suspend fun decryptMedia(channelId: ChannelId, packet: MediaPacket): Result<ByteArray>

    /** Applies a pairwise-encrypted sender-key envelope addressed to us. */
    suspend fun handleEnvelopeReceived(envelope: KeyEnvelope): Result<Unit>
}

interface ChannelManager {
    val channels: Flow<List<ChannelInfo>>
    suspend fun refresh(): Result<Unit>
    suspend fun createChannel(name: String): Result<ChannelInfo>
    suspend fun joinChannel(inviteCode: String): Result<ChannelInfo>
    suspend fun leaveChannel(id: ChannelId): Result<Unit>
    suspend fun deleteChannel(id: ChannelId): Result<Unit>
    suspend fun createInvite(id: ChannelId): Result<InvitePayload>
    suspend fun validateInvite(code: String): Result<Boolean>
    suspend fun setChannelEnabled(id: ChannelId, enabled: Boolean): Result<Unit>
    suspend fun members(id: ChannelId): Result<List<Member>>
    suspend fun removeMember(id: ChannelId, userId: DeviceId): Result<Unit>

    /**
     * Asks the authoritative online backend to rotate the channel epoch. Local
     * mode keeps the host's fixed epoch; test doubles that do not model epochs
     * can rely on the default failure.
     */
    suspend fun rotateEpoch(id: ChannelId): Result<Long> =
        Result.failure(UnsupportedOperationException("Epoch rotation is not supported"))

    /**
     * Peer devices to hand group sender keys to. Offline there is no prekey
     * directory, so key distribution uses this explicit list instead of
     * per-device session establishment; the default keeps online behaviour.
     */
    suspend fun peerDevices(id: ChannelId): Result<List<DeviceId>> =
        members(id).map { list -> list.map { it.deviceId } }
}

interface ParticipantPresence {
    fun observe(channelId: ChannelId): Flow<List<Member>>
    val activeChannelMembers: StateFlow<List<Member>>
    suspend fun setActiveChannel(channelId: ChannelId?)
}

sealed interface ConnectionTransition {
    data class Changed(val from: ConnectionState, val to: ConnectionState) : ConnectionTransition

    /**
     * §8: never a silent downgrade. When internet is lost but local hosts are
     * discovered, the UI must ask the user before switching (re-establishes
     * security sessions afterwards).
     */
    data class RequiresUserDecision(
        val reason: String,
        val localHosts: List<LocalHostInfo>,
    ) : ConnectionTransition
}

/**
 * Which link the app is currently talking over. Before this existed the mode was
 * a private field inside the monitor PLUS a mutable flag on a separate
 * `ModeHolder` that [SessionController] patched by pattern-matching transition
 * pairs — two sources of truth that could disagree (and did: a failed local
 * switch left `useLocal = true` with no local socket, so every send went to a
 * dead transport). The monitor owns the truth now; everyone else observes it.
 */
enum class LinkMode { ONLINE, LOCAL }

interface ConnectionMonitor {
    val state: StateFlow<ConnectionState>
    val transitions: Flow<ConnectionTransition>
    val localHosts: StateFlow<List<LocalHostInfo>>

    /** Authoritative ONLINE/LOCAL switch. Only confirmSwitchToLocal/Online change it. */
    val linkMode: StateFlow<LinkMode>

    /** §8: current unresolved decision the user must act on (internet lost, local hosts found). */
    val pendingDecision: StateFlow<ConnectionTransition.RequiresUserDecision?>
    fun dismissPendingDecision()

    suspend fun start()
    suspend fun stop()

    /** Explicit user-confirmed switch (online ↔ local). Re-runs session establishment. */
    suspend fun confirmSwitchToLocal(host: LocalHostInfo): Result<Unit>
    suspend fun confirmSwitchToOnline(): Result<Unit>

    /** Manual re-probe of known local hosts (NSD). */
    suspend fun probeLocalHosts()
}

interface PushToTalkController {
    val floorState: StateFlow<com.securetalk.core.common.model.FloorState>
    val transmitting: StateFlow<Boolean>

    /**
     * Device currently holding the floor of the active channel WITHOUT being us
     * (null = nobody else is speaking). The server broadcasts floor grants to
     * everyone; without exposing this the far side saw an idle PTT button while
     * someone was talking and had no idea the channel was busy.
     */
    val remoteSpeaker: StateFlow<com.securetalk.core.common.model.DeviceId?>

    /** press -> floor.request -> await granted -> start TX. */
    suspend fun press(): Result<Unit>

    /** release -> floor.release -> stop TX. */
    suspend fun release()

    /** Scopes PTT to a channel; releasing when switching channels mid-TX. */
    fun setActiveChannel(channelId: com.securetalk.core.common.model.ChannelId?)

    /** Cancels everything (called from onDispose / service shutdown). */
    fun cancel()
}
