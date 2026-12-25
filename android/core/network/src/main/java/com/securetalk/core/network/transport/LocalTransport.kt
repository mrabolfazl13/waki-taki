package com.securetalk.core.network.transport

import com.securetalk.core.network.auth.TokenManager
import kotlinx.coroutines.CoroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.UUID

/**
 * Local (offline) mode transport (ARCHITECTURE §2.2): plain HTTP+WS against an
 * Android local host service (Ktor) running on another device in the same
 * Wi-Fi/hotspot. The host only routes opaque envelopes — it never holds keys.
 *
 * Unlike the online backend, the local host requires an explicit operator
 * approval for every join, so this transport sends a display name and a fresh
 * request id with each `join` frame.
 */
class LocalTransport(
    client: OkHttpClient,
    scope: CoroutineScope,
    private val tokens: TokenManager,
    private var host: String = "127.0.0.1",
    private var port: Int = 53317,
    deviceId: String = "",
) : BaseWsTransport(client, scope, deviceId) {

    @Volatile
    private var displayName: String = ""
    @Volatile
    private var channelName: String = ""

    fun updateEndpoint(newHost: String, newPort: Int) {
        val changed = host != newHost || port != newPort
        host = newHost
        port = newPort
        if (changed) {
            // A socket already CONNECTED to an older host makes BaseWsTransport.connect()
            // return success without opening the new endpoint — silently keeping the
            // device on the old host. Cancel the stale socket synchronously so the
            // next connect() really dials (newHost, newPort).
            approvedChannelId = null
            invalidateSocketCallbacks()
            webSocket?.cancel()
            webSocket = null
            _state.value = com.securetalk.core.common.model.TransportState.DISCONNECTED
        }
    }

    // A LAN peer answers in milliseconds. Waiting 12 s + 30 s backoff per failed
    // attempt to a stale hotspot IP kept PTT stuck on "Transport unavailable" for
    // 2 minutes in field logs — fail fast and retry quickly on a local network.
    override val handshakeTimeoutMs: Long get() = 4_000L
    override val maxReconnectDelayMs: Long get() = 3_000L

    /** Shown to the host operator in the pending-join list. */
    fun setDisplayName(name: String) {
        displayName = name.trim().ifBlank { "مهمان" }
    }

    /** Channel name shown in the host's pending-request list. */
    fun setPendingChannelName(name: String) {
        channelName = name
    }

    override val joinDisplayName: String get() = displayName
    override val joinChannelName: String get() = channelName
    override fun nextJoinRequestId(): String = UUID.randomUUID().toString()

    /** Channel the host already approved us for (guests only; the host joins itself). */
    @Volatile
    private var approvedChannelId: String? = null

    /**
     * Re-selecting the channel we are already in must NOT file a second join
     * request: the host would show the same device twice and the operator would
     * keep approving a member who is already inside. A different channel resets it.
     */
    override fun sendJoinIfPossible() {
        val channel = activeChannel ?: return
        val approved = approvedChannelId
        if (approved != null && approved != channel.value) approvedChannelId = null
        if (approved != null && approved == channel.value) return
        super.sendJoinIfPossible()
    }

    /** A reconnect invalidates the approval: the host drops state with the socket. */
    override fun onOpenHook() {
        approvedChannelId = null
    }

    /** Called once the host confirms the join (`joined` / `join.approved`). */
    fun markJoinApproved(channelId: String) {
        approvedChannelId = channelId
    }

    override fun onIncomingEvent(event: com.securetalk.core.common.protocol.WsEvent) {
        when (event) {
            is com.securetalk.core.common.protocol.WsEvent.Joined ->
                approvedChannelId = event.channelId.value
            is com.securetalk.core.common.protocol.WsEvent.JoinApproved ->
                approvedChannelId = event.channelId.value
            else -> Unit
        }
    }

    override fun buildRequest(): Request {
        // LocalHostServer authenticates by device_id, not by an internet JWT.
        val id = deviceId.ifBlank { "unknown-device" }
        val url = "ws://$host:$port/api/v1/ws?device_id=$id"
        return Request.Builder().url(url).build()
    }
}
