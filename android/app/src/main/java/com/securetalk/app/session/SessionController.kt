package com.securetalk.app.session

import com.securetalk.app.di.ModeHolder
import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.ConnectionTransition
import com.securetalk.core.common.domain.GroupKeyManager
import com.securetalk.core.common.domain.ParticipantPresence
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.TransportState
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.database.dao.ChannelDao
import com.securetalk.core.network.impl.AuthRepository
import com.securetalk.core.security.group.EnvelopeTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Session glue started once at app start:
 *  1. ConnectionMonitor lifecycle + mode switch bookkeeping (ModeHolder, §8).
 *  2. Incoming pairwise sender-key envelopes -> GroupKeyManager.
 *  3. Incoming media.recv binary frames -> decrypt (epoch/sender/seq validation,
 *     replay window) -> AudioEngine playback.
 *  4. On channel activation: start playback; on `channel.event` epoch rotation:
 *     re-fetch envelopes.
 */
@Singleton
class SessionController @Inject constructor(
    private val monitor: ConnectionMonitor,
    private val transport: com.securetalk.core.common.domain.CommunicationTransport,
    private val audioEngine: AudioEngine,
    private val groupKeyManager: GroupKeyManager,
    private val envelopeTransport: EnvelopeTransport,
    private val channelManager: ChannelManager,
    private val presence: ParticipantPresence,
    private val modeHolder: ModeHolder,
    private val auth: AuthRepository,
    private val channelDao: ChannelDao,
    private val identity: com.securetalk.core.security.session.DeviceIdentityManager,
    @com.securetalk.app.di.LocalTransportQualifier
    private val localTransport: com.securetalk.core.network.transport.LocalTransport,
    private val settings: com.securetalk.core.database.data.SettingsRepository,
    private val localChannels: com.securetalk.core.network.impl.LocalChannelManager,
    private val scope: CoroutineScope,
) {

    private val activeChannel = AtomicReference<ChannelId?>(null)

    /**
     * Media frames are decrypted and handed to playback through ONE ordered
     * consumer. The previous code did `scope.launch { decryptMedia ... }` per
     * packet on a multi-threaded dispatcher: at 50 fps, two adjacent packets
     * could finish decryption in reverse order and enter the jitter buffer
     * swapped, so Opus/AAC decoded garbled or stuttering audio even when every
     * packet arrived. A single-consumer Channel preserves arrival order.
     */
    private val mediaQueue = Channel<WsEvent.MediaReceived>(
        capacity = 256,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    private var started = false

    fun start() {
        if (started) return
        started = true

        scope.launch { monitor.start() }

        scope.launch {
            // The local transport defaults to 127.0.0.1 (the device itself). After a
            // restart that made every offline channel point at nothing, so the last
            // confirmed host is re-applied before any channel is opened.
            runCatching {
                val saved = settings.settings.first()
                if (saved.localHostAddress.isNotBlank() && saved.localHostPort > 0) {
                    localTransport.updateEndpoint(saved.localHostAddress, saved.localHostPort)
                }
            }
        }

        scope.launch {
            // The socket is opened at app start, i.e. before any token exists on a
            // fresh install: the server then closes it with 4401. Re-open it as soon
            // as a session is established, otherwise PTT fails with
            // "Transport unavailable" for the rest of the process lifetime.
            auth.session.collect { session ->
                if (session.authenticated && transport.state.value != TransportState.CONNECTED) {
                    runCatching { transport.connect() }
                }
            }
        }

        scope.launch {
            // Publish our PUBLIC prekey bundle to the local host as soon as the
            // offline socket opens (and again after every reconnect — the host
            // drops all per-socket state). Peers fetch it from the relay to open
            // the pairwise sessions that carry sender keys; without this the
            // sender-key distribution had no directory to ask and offline voice
            // stayed silent even though the connection looked healthy.
            localTransport.state.collect { state ->
                DiagLog.i(TAG, "local transport state=$state")
                if (state == TransportState.CONNECTED) publishLocalBundle()
            }
        }

        scope.launch {
            monitor.transitions.collect { transition ->
                when (transition) {
                    is ConnectionTransition.Changed -> {
                        // Only the explicit confirmSwitchTo* path emits this exact
                        // pair after a user decision; passive probing never sets
                        // LOCAL_AVAILABLE any more (§8: no silent downgrade).
                        if (transition.to == ConnectionState_LOCAL_AVAILABLE &&
                            transition.from == com.securetalk.core.common.model.ConnectionState.ONLINE_CONNECTED
                        ) {
                            modeHolder.useLocal = true
                        } else if (transition.to == com.securetalk.core.common.model.ConnectionState.ONLINE_CONNECTED &&
                            transition.from == ConnectionState_LOCAL_AVAILABLE
                        ) {
                            modeHolder.useLocal = false
                        }
                    }
                    is ConnectionTransition.RequiresUserDecision -> Unit // UI decides
                }
            }
        }

        scope.launch {
            // Pairwise-encrypted sender-key envelopes arriving via WS/REST
            envelopeTransport.incoming.collect { envelope ->
                groupKeyManager.handleEnvelopeReceived(envelope)
            }
        }

        scope.launch {
            transport.events.collect { event ->
                when (event) {
                    is WsEvent.Joined -> onJoined(event)
                    is WsEvent.MediaReceived -> onMedia(event)
                    is WsEvent.ChannelEvent -> onChannelEvent(event)
                    is WsEvent.ChannelEnabled -> onChannelEnabled(event)
                    is WsEvent.MemberRevoked -> onMemberRevoked(event)
                    is WsEvent.MemberRestored -> onMemberRestored(event)
                    is WsEvent.RosterUpdated -> cacheRosterPeers(event.channelId.value, event.present)
                    else -> Unit
                }
            }
        }

        scope.launch {
            // Single ordered media consumer (see [mediaQueue]).
            for (event in mediaQueue) {
                decryptAndSubmit(event)
            }
        }

        scope.launch {
            // Track the active channel from presence so media decrypt routes into playback.
            presence.activeChannelMembers.collect { members ->
                if (members.isEmpty() && activeChannel.get() != null) {
                    setActiveChannelForPlayback(null)
                }
            }
        }
    }

    fun setActiveChannelForPlayback(channelId: String?) {
        DiagLog.i(TAG, "setActiveChannelForPlayback -> ${channelId ?: "null"}")
        val previous = activeChannel.getAndSet(channelId?.let(::ChannelId))
        if (previous == null && channelId != null) {
            scope.launch { audioEngine.startPlayback(ChannelId(channelId)) }
        }
        if (previous != null && channelId == null) {
            scope.launch { audioEngine.stopPlayback() }
        }
        if (previous != null && channelId != null && previous.value != channelId) {
            scope.launch {
                audioEngine.stopPlayback()
                audioEngine.startPlayback(ChannelId(channelId))
            }
        }
    }

    /** A successful WS join is the point at which playback and key pull begin. */
    private fun onJoined(event: WsEvent.Joined) {
        DiagLog.i(TAG, "JOINED channel=${event.channelId.value} present=${event.present.map { it.deviceId.value.take(8) }}")
        setActiveChannelForPlayback(event.channelId.value)
        publishLocalBundle()
        cacheRosterPeers(event.channelId.value, event.present)
        scope.launch { channelDao.updateEnabled(event.channelId.value, event.enabled) }
        scope.launch {
            (envelopeTransport as? com.securetalk.core.network.impl.EnvelopeTransportImpl)
                ?.fetchPending(event.channelId)
                ?.onSuccess { envelopes ->
                    envelopes.forEach { groupKeyManager.handleEnvelopeReceived(it) }
                }
        }
    }

    /**
     * Feeds the host's authoritative roster into the local channel cache, so the
     * sender-key distributor always targets exactly who is in the channel NOW.
     *
     * Offline the Room member table used to hold only this device's own row (and
     * at best a snapshot from the moment this device joined): the host learned
     * about later-joining guests never, and guests entering via the channel list
     * learned about nobody. Distribution then encrypted envelopes for an empty
     * list — no key ever arrived on the far side and every media packet failed
     * decryption. The host broadcasts `presence.roster` after every
     * join/approve/leave/revoke, so this keeps the target list live in all flows
     * (QR screen, channel list, host loopback) without depending on Room state.
     */
    private fun cacheRosterPeers(channelId: String, present: List<com.securetalk.core.common.protocol.PresentDevice>) {
        // Local-host rosters only: online member management must not be polluted
        // with synthetic "عضو محلی" rows.
        if (!modeHolder.useLocal) return
        val ids = present.map { it.deviceId.value }.filter { it.isNotBlank() }
        if (ids.isEmpty()) return
        DiagLog.i(TAG, "roster cache channel=$channelId devices=${ids.map { it.take(8) }}")
        scope.launch {
            runCatching {
                localChannels.cachePeers(channelId, ids.map { com.securetalk.core.common.model.DeviceId(it) })
            }
        }
    }

    /**
     * Publishes this device's PUBLIC prekey bundle to the local host relay, so any
     * peer can open an X3DH session with us and hand us its sender key. Public key
     * material only; the host stores it opaquely (§2.2).
     */
    private fun publishLocalBundle() {
        scope.launch {
            runCatching {
                val bundle = identity.publicBundle()
                val sent = localTransport.send(
                    com.securetalk.core.common.protocol.WsCommand.BundlePublish(
                        bundle.deviceId,
                        bundle,
                    ),
                )
                if (sent.isSuccess) {
                    DiagLog.i(TAG, "bundle published for device ${bundle.deviceId.value.take(8)}")
                } else {
                    DiagLog.e(TAG, "bundle publish FAILED: ${sent.exceptionOrNull()?.message}")
                }
            }.onFailure { DiagLog.e(TAG, "bundle publish crashed", it) }
        }
    }

    private fun onMedia(event: WsEvent.MediaReceived) {
        // Enqueue rather than launch: one consumer decrypts in arrival order.
        if (!mediaQueue.trySend(event).isSuccess && DiagLog.shouldLog("sess_media_full", first = 3, every = 100)) {
            DiagLog.w(TAG, "media queue full — dropping oldest (seq=${event.packet.sequence})")
        }
    }

    private suspend fun decryptAndSubmit(event: WsEvent.MediaReceived) {
        val channelId = activeChannel.get()
        if (channelId == null) {
            if (DiagLog.shouldLog("sess_media_nochan", first = 3, every = 100)) {
                DiagLog.w(TAG, "media RECEIVED but no active channel — dropped (seq=${event.packet.sequence})")
            }
            return
        }
        groupKeyManager.decryptMedia(channelId, event.packet)
            .onSuccess { decoded ->
                if (DiagLog.shouldLog("sess_media_ok", first = 3, every = 100)) {
                    DiagLog.i(TAG, "media DECRYPTED seq=${event.packet.sequence} -> ${decoded.size}B, submitting to playback")
                }
                audioEngine.submitEncoded(channelId, decoded)
            }
            .onFailure {
                // stale epoch / replay / revoked sender: drop silently (§3.3)
            }
    }

    private fun onChannelEvent(event: WsEvent.ChannelEvent) {
        if (event.kind == WsEvent.ChannelEventKind.EPOCH_ROTATED && event.channelId == activeChannel.get()) {
            scope.launch {
                // new epoch: fetch envelopes addressed to us (online REST path)
                (envelopeTransport as? com.securetalk.core.network.impl.EnvelopeTransportImpl)
                    ?.fetchPending(event.channelId)
                    ?.onSuccess { envelopes -> envelopes.forEach { groupKeyManager.handleEnvelopeReceived(it) } }
            }
        }
    }

    /** Owner toggled the PTT gate: keep Room in sync so the UI reacts at once. */
    private fun onChannelEnabled(event: WsEvent.ChannelEnabled) {
        scope.launch { channelDao.updateEnabled(event.channelId.value, event.enabled) }
    }

    /**
     * The host cut this device off. Stop playback immediately — otherwise "cut" is
     * only a label and audio keeps flowing — and mark the channel disabled so PTT
     * refuses to transmit.
     */
    private fun onMemberRevoked(event: WsEvent.MemberRevoked) {
        if (activeChannel.get() == event.channelId) {
            setActiveChannelForPlayback(null)
        }
        scope.launch { channelDao.updateEnabled(event.channelId.value, false) }
    }

    /** The host re-admitted this device; playback resumes once it joins again. */
    private fun onMemberRestored(event: WsEvent.MemberRestored) {
        scope.launch { channelDao.updateEnabled(event.channelId.value, true) }
    }

    private companion object {
        const val TAG = "Session"

        // avoid importing ConnectionState name collision confusion
        val ConnectionState_LOCAL_AVAILABLE = com.securetalk.core.common.model.ConnectionState.LOCAL_AVAILABLE
    }
}
