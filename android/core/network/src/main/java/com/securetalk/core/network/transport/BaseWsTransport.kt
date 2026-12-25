package com.securetalk.core.network.transport

import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.MediaPacketCodec
import com.securetalk.core.common.model.TransportState
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.common.protocol.WsProtocol
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Shared WebSocket plumbing for OnlineTransport and LocalTransport.
 * Text frames = JSON envelopes (`{"type": "...", "data": {...}}`); binary frames
 * = media packets (`epoch(4)|sender(16)|seq(4)|ciphertext`) per ARCHITECTURE §6.
 *
 * Connection lifecycle guarantees:
 *  - [connect] reports success only after the handshake completed (`onOpen`), so a
 *    caller can never believe it is connected while the server has not accepted it.
 *  - Server-initiated closes (token expiry, hub restart, network flap) are retried
 *    with exponential backoff; only a user [disconnect] or a revoked device
 *    (close 4403) stops the loop.
 *  - Close 4401 means the access token was rejected: [onAuthRejected] gets one
 *    chance to refresh it before the socket is re-opened.
 */
abstract class BaseWsTransport(
    protected val client: OkHttpClient,
    protected val scope: CoroutineScope,
    protected val deviceId: String = "",
) : CommunicationTransport {

    private val _events = MutableSharedFlow<WsEvent>(replay = 0, extraBufferCapacity = 256)
    override val events: SharedFlow<WsEvent> = _events.asSharedFlow()

    protected val _state = MutableStateFlow(TransportState.DISCONNECTED)
    override val state: StateFlow<TransportState> = _state.asStateFlow()

    protected var webSocket: WebSocket? = null
    private val userInitiatedClose = AtomicBoolean(false)
    private val connectionGeneration = java.util.concurrent.atomic.AtomicLong(0)
    private var reconnectAttempt = 0
    @Volatile protected var activeChannel: ChannelId? = null

    /** Completed by onOpen/onFailure/onClosed so `connect()` can await the handshake. */
    private val openSignal = AtomicReference<CompletableDeferred<Boolean>?>(null)
    private val connectMutex = Mutex()
    private var reconnectJob: Job? = null

    /** Set when the server rejected our token and no refresh was possible. */
    @Volatile private var authBlocked = false

    /** URL and per-mode auth for the WS endpoint. */
    protected abstract fun buildRequest(): Request
    protected open fun onOpenHook() = Unit
    protected open fun maxReconnectAttempts(): Int = Int.MAX_VALUE

    /** Max wait for the WS handshake; local LAN links override this with a shorter budget. */
    protected open val handshakeTimeoutMs: Long get() = HANDSHAKE_TIMEOUT_MS

    /** Upper bound on exponential reconnect backoff. */
    protected open val maxReconnectDelayMs: Long get() = 30_000L

    /**
     * Called when the server rejects the handshake token (close 4401).
     * Return true when a fresh token was obtained and the socket may be retried.
     */
    protected open suspend fun onAuthRejected(): Boolean = false

    /** Offline transports supply these so the host can show a named approval request. */
    protected open val joinDisplayName: String get() = ""
    protected open val joinChannelName: String get() = ""
    protected open fun nextJoinRequestId(): String = ""

    override suspend fun connect(): Result<Unit> = connectMutex.withLock {
        userInitiatedClose.set(false)
        authBlocked = false
        when (_state.value) {
            TransportState.CONNECTED -> return@withLock Result.success(Unit)
            TransportState.CONNECTING -> {
                // Someone else (reconnect loop or another caller) is mid-handshake.
                val pending = openSignal.get()
                    ?: return@withLock Result.failure(IllegalStateException("Connecting"))
                val opened = withTimeoutOrNull(handshakeTimeoutMs) { pending.await() } ?: false
                return@withLock if (opened) {
                    Result.success(Unit)
                } else {
                    Result.failure(IllegalStateException("WebSocket handshake failed"))
                }
            }
            else -> Unit
        }
        openSocket()
    }

    /** Opens the socket and suspends until the handshake succeeds or fails. */
    private suspend fun openSocket(): Result<Unit> {
        if (_state.value == TransportState.CONNECTED) return Result.success(Unit)

        val request = try {
            buildRequest()
        } catch (e: Exception) {
            _state.value = TransportState.DISCONNECTED
            return Result.failure(e)
        }

        val signal = CompletableDeferred<Boolean>()
        openSignal.set(signal)
        _state.value = TransportState.CONNECTING

        // Each socket gets its own listener generation: async close/failure
        // callbacks from a superseded socket must not touch the new handshake.
        val generation = connectionGeneration.incrementAndGet()
        val socket = try {
            client.newWebSocket(request, listener(generation))
        } catch (e: Exception) {
            openSignal.compareAndSet(signal, null)
            _state.value = TransportState.DISCONNECTED
            return Result.failure(e)
        }
        webSocket = socket

        val opened = withTimeoutOrNull(handshakeTimeoutMs) { signal.await() } ?: false
        if (opened) return Result.success(Unit)

        // Handshake failed or timed out: drop the half-open socket and retry.
        if (!userInitiatedClose.get() && !authBlocked) {
            runCatching { socket.cancel() }
            _state.value = TransportState.RECONNECTING
            scheduleReconnect()
        }
        return Result.failure(IllegalStateException("WebSocket handshake failed"))
    }

    /** Makes callbacks from the current socket stale (e.g. endpoint switch). */
    protected fun invalidateSocketCallbacks() {
        connectionGeneration.incrementAndGet()
    }

    override suspend fun disconnect() {
        userInitiatedClose.set(true)
        invalidateSocketCallbacks()
        reconnectJob?.cancel()
        reconnectJob = null
        openSignal.getAndSet(null)?.complete(false)
        webSocket?.close(1000, "client disconnect")
        webSocket = null
        _state.value = TransportState.DISCONNECTED
    }

    override suspend fun send(command: WsCommand): Result<Unit> {
        val ws = webSocket
        if (ws == null) {
            onSocketDead()
            return Result.failure(IllegalStateException("Not connected"))
        }
        val text = WsProtocol.encode(command)
        if (ws.send(text)) return Result.success(Unit)
        // OkHttp returns false once the socket is closed/failed: recover in background.
        onSocketDead()
        return Result.failure(IllegalStateException("Send failed"))
    }

    override suspend fun sendMedia(packet: MediaPacket) {
        val ws = webSocket
        if (ws == null) {
            if (DiagLog.shouldLog("ws_media_nosock", first = 3, every = 100)) {
                DiagLog.e("WS", "sendMedia: socket is null (packet seq=${packet.sequence} dropped)")
            }
            onSocketDead()
            return
        }
        val bytes = runCatching { MediaPacketCodec.encode(packet) }.getOrNull()
        if (bytes == null) {
            if (DiagLog.shouldLog("ws_media_enc", first = 3, every = 100)) {
                DiagLog.e("WS", "sendMedia: MediaPacketCodec.encode FAILED (seq=${packet.sequence} sender=${packet.sender.value.take(8)})")
            }
            return
        }
        if (!ws.send(bytes.toByteString())) {
            if (DiagLog.shouldLog("ws_media_send", first = 3, every = 100)) {
                DiagLog.e("WS", "sendMedia: ws.send returned false (seq=${packet.sequence})")
            }
            onSocketDead()
        }
    }

    override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> {
        // Default: WS relay (local mode). Online transport overrides with REST.
        return send(
            WsCommand.KeyEnvelopeRelay(
                envelope.channelId,
                envelope.recipientDeviceId,
                envelope.epoch,
                java.util.Base64.getEncoder().encodeToString(envelope.ciphertext),
            ),
        )
    }

    override suspend fun setActiveChannel(channelId: ChannelId?) {
        activeChannel = channelId
        sendJoinIfPossible()
    }

    /** Backend/local host require an explicit join before floor or media (§6). */
    protected open fun sendJoinIfPossible() {
        val channel = activeChannel ?: return
        val id = deviceId
        if (id.isBlank() || webSocket == null) return
        scope.launch {
            send(
                WsCommand.Join(
                    channelId = channel,
                    deviceId = DeviceId(id),
                    displayName = joinDisplayName,
                    requestId = nextJoinRequestId(),
                    channelName = joinChannelName,
                ),
            )
        }
    }

    protected fun emit(event: WsEvent) {
        _events.tryEmit(event)
    }

    /** Hook for transport-specific bookkeeping before an event is published. */
    protected open fun onIncomingEvent(event: WsEvent) = Unit

    /** A closed/failed socket must never keep looking "connected" to the UI. */
    private fun onSocketDead() {
        if (userInitiatedClose.get()) return
        if (_state.value == TransportState.CONNECTED || _state.value == TransportState.CONNECTING) {
            _state.value = TransportState.RECONNECTING
        }
        // Only recover from a state that expects a live socket; a DISCONNECTED
        // transport (no token yet, revoked device) must not spin a retry loop.
        if (_state.value == TransportState.RECONNECTING) scheduleReconnect()
    }

    private fun listener(generation: Long) = object : WebSocketListener() {
        private fun stale(): Boolean = connectionGeneration.get() != generation

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (stale()) return
            reconnectAttempt = 0
            _state.value = TransportState.CONNECTED
            DiagLog.i("WS", "socket OPEN (${this@BaseWsTransport.javaClass.simpleName})")
            openSignal.getAndSet(null)?.complete(true)
            onOpenHook()
            // Re-join after reconnect: the server drops all state for the old socket.
            sendJoinIfPossible()
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            if (stale()) return
            val decoded = WsProtocol.decode(text)
            if (decoded == null) {
                if (DiagLog.shouldLog("ws_decode_drop", first = 5, every = 50)) {
                    DiagLog.w("WS", "text frame DROPPED (decode=null): ${text.take(120)}")
                }
                return
            }
            onIncomingEvent(decoded)
            emit(decoded)
        }

        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            if (stale()) return
            val decoded = WsProtocol.decodeMedia(bytes.toByteArray())
            if (decoded == null) {
                if (DiagLog.shouldLog("ws_media_drop", first = 3, every = 100)) {
                    DiagLog.w("WS", "binary frame DROPPED (${bytes.size}B could not be decoded)")
                }
                return
            }
            emit(decoded)
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            // A superseded socket's async close/failure must never complete the
            // handshake signal or drive the state of a freshly reconnected socket.
            if (stale()) return
            DiagLog.i("WS", "socket CLOSED code=$code reason=$reason")
            if (userInitiatedClose.get()) {
                openSignal.getAndSet(null)?.complete(false)
                _state.value = TransportState.DISCONNECTED
                return
            }
            // 4403 = device revoked: retrying would loop forever.
            if (code == CLOSE_DEVICE_REVOKED) {
                openSignal.getAndSet(null)?.complete(false)
                _state.value = TransportState.DISCONNECTED
                return
            }
            if (code == CLOSE_INVALID_TOKEN) {
                // Access token rejected: refresh once, then re-open with the new token.
                openSignal.getAndSet(null)?.complete(false)
                _state.value = TransportState.RECONNECTING
                scope.launch {
                    val refreshed = runCatching { onAuthRejected() }.getOrDefault(false)
                    if (refreshed) {
                        connect()
                    } else {
                        // No usable token (logged out / refresh revoked): stop retrying,
                        // otherwise every backoff round spams the server with a 4401.
                        authBlocked = true
                        _state.value = TransportState.DISCONNECTED
                    }
                }
                return
            }
            openSignal.getAndSet(null)?.complete(false)
            _state.value = TransportState.RECONNECTING
            scheduleReconnect()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (stale()) return
            DiagLog.e("WS", "socket FAILURE (${this@BaseWsTransport.javaClass.simpleName})", t)
            openSignal.getAndSet(null)?.complete(false)
            if (userInitiatedClose.get()) {
                _state.value = TransportState.DISCONNECTED
                return
            }
            _state.value = TransportState.RECONNECTING
            scheduleReconnect()
        }
    }

    private fun scheduleReconnect() {
        if (userInitiatedClose.get() || authBlocked) return
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            while (!userInitiatedClose.get() && !authBlocked) {
                val attempt = ++reconnectAttempt
                if (attempt > maxReconnectAttempts()) {
                    _state.value = TransportState.DISCONNECTED
                    return@launch
                }
                // exponential backoff, capped at 30 s
                delay(minOf(500L * (1L shl minOf(attempt, 6)), maxReconnectDelayMs))
                if (userInitiatedClose.get() || authBlocked) return@launch
                if (openSocket().isSuccess) return@launch
            }
        }
    }

    protected fun DeviceId.id(): String = value

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 12_000L
        const val CLOSE_INVALID_TOKEN = 4401
        const val CLOSE_DEVICE_REVOKED = 4403
    }
}
