package com.securetalk.core.network.transport

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.network.api.DistributeKeysRequest
import com.securetalk.core.network.api.EnvelopeDto
import com.securetalk.core.network.api.RefreshRequest
import com.securetalk.core.network.api.SecureTalkApi
import com.securetalk.core.network.auth.TokenManager
import kotlinx.coroutines.CoroutineScope
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Internet mode transport (ARCHITECTURE §2.1): HTTPS REST + WSS against the
 * FastAPI backend. Key envelope distribution goes through the REST
 * `keys/distribute` endpoint; media travels as binary WS frames.
 */
class OnlineTransport(
    client: OkHttpClient,
    scope: CoroutineScope,
    private val api: SecureTalkApi,
    private val tokens: TokenManager,
    private val baseUrl: () -> String,
    deviceId: String = "",
) : BaseWsTransport(client, scope, deviceId) {

    override fun buildRequest(): Request {
        // No token yet (app opened on the login screen): do not open a socket that the
        // server would immediately close with 4401, and do not retry it in a loop.
        val token = tokens.accessToken
        check(!token.isNullOrBlank()) { "no access token yet" }
        // baseUrl is the server origin (no /api/v1); append the WS path exactly once.
        // Read on every connect/reconnect so a runtime server-URL change applies.
        val httpUrl = baseUrl().trimEnd('/').toHttpUrl()
        val host = httpUrl.host.lowercase()
        val local = host == "localhost" || host == "127.0.0.1" || host == "::1" ||
            host.startsWith("10.") || host.startsWith("192.168.") ||
            Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
        if (httpUrl.scheme != "https" && !local) {
            // Fail closed on cleartext online sockets: the WS URL carries the auth
            // token and the session metadata. LAN/offline mode uses LocalTransport.
            error("HTTPS/WSS is required for non-local server $host")
        }
        val wsUrl = httpUrl.newBuilder()
            .scheme(if (httpUrl.scheme == "https") "wss" else "ws")
            .addPathSegment("api")
            .addPathSegment("v1")
            .addPathSegment("ws")
            .addQueryParameter("token", token)
            .build()
        return Request.Builder().url(wsUrl).build()
    }

    /**
     * The server closed the socket with 4401 (access token rejected). Refresh the
     * pair once — REST keeps working through the authenticator, but the WS token
     * lives in the connect URL and would otherwise stay stale forever.
     */
    override suspend fun onAuthRejected(): Boolean {
        val refresh = tokens.refreshToken ?: return false
        val pair = runCatching { api.refresh(RefreshRequest(refresh)) }.getOrNull() ?: return false
        tokens.update(pair.access_token, pair.refresh_token, pair.expires_in)
        return true
    }

    override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = try {
        val response = api.distributeKeys(
            envelope.channelId.value,
            DistributeKeysRequest(
                sender_device_id = deviceId,
                epoch = envelope.epoch,
                envelopes = listOf(
                    EnvelopeDto(
                        recipient_device_id = envelope.recipientDeviceId.value,
                        epoch = envelope.epoch,
                        envelope_ciphertext = java.util.Base64.getEncoder().encodeToString(envelope.ciphertext),
                    ),
                ),
            ),
        )
        if (response.isSuccessful) Result.success(Unit) else Result.failure(IllegalStateException("distribute failed: ${response.code()}"))
    } catch (e: Exception) {
        Result.failure(e)
    }
}
