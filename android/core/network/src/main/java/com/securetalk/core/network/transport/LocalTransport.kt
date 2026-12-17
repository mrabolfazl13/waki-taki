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
        host = newHost
        port = newPort
    }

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

    override fun buildRequest(): Request {
        // LocalHostServer authenticates by device_id, not by an internet JWT.
        val id = deviceId.ifBlank { "unknown-device" }
        val url = "ws://$host:$port/api/v1/ws?device_id=$id"
        return Request.Builder().url(url).build()
    }
}
