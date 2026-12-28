package com.securetalk.core.network.localhost

import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.model.MediaPacketCodec
import io.ktor.server.application.Application
import io.ktor.server.application.call
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.WebSocketSession
import io.ktor.websocket.readBytes
import io.ktor.websocket.readText
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.http.ContentType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Embedded local host (ARCHITECTURE §2.2, Ktor CIO) implementing the SAME WS
 * protocol as the backend:
 *
 *  - GET /health
 *  - GET /channels — the channels the host operator is willing to share
 *  - WS /api/v1/ws — envelope routing, floor control (authoritative copy,
 *    [LocalFloorController]), binary media relay fan-out.
 *
 * SECURITY INVARIANT: the host never holds group media keys and CANNOT decrypt
 * media. It parses only the plaintext header (epoch | sender | seq) to check
 * floor ownership and fan the identical binary payload to other members.
 * `keys.envelope` frames are routed by recipient_device_id as opaque bytes.
 *
 * Join approval: a client that sends a `join` with a `request_id` stays pending
 * until the host operator calls [approve]. No `joined` frame is emitted early,
 * so an unapproved device cannot send floor requests or media.
 */
class LocalHostServer(
    private val scope: CoroutineScope,
    private val ownDeviceId: String = "",
    private val ownDisplayName: String = "میزبان",
) {

    data class PendingJoin(
        val requestId: String,
        val deviceId: String,
        val displayName: String,
        val channelId: String,
        val channelName: String,
    )

    data class ChannelListing(val id: String, val name: String)

    /** An approved member of `channelId`, as advertised in the `joined` roster. */
    data class PresentMember(
        val deviceId: String,
        val displayName: String,
        val host: Boolean = false,
    )

    private val floor = LocalFloorController()
    private val json = Json { ignoreUnknownKeys = true }

    /** deviceId -> outgoing WS session. */
    private val sessions = ConcurrentHashMap<String, WebSocketSession>()
    /** deviceId -> channels it joined (used to scope media fan-out). */
    private val deviceChannels = ConcurrentHashMap<String, MutableSet<String>>()
    /** deviceId -> display name, for the roster advertised to guests. */
    private val deviceNames = ConcurrentHashMap<String, String>()
    /**
     * deviceId -> published PUBLIC prekey bundle (opaque JSON, stored verbatim).
     * Offline there is no REST key directory, so peers fetch each other's bundle
     * through this relay to open the pairwise sessions that carry sender keys.
     * The host never holds private keys or group media keys (§2.2).
     */
    private val deviceBundles = ConcurrentHashMap<String, JsonObject>()
    /**
     * Channels the host operator joined with this device. Kept separately from
     * [deviceChannels] so the roster can list the host as a real member from the
     * moment it picks a channel (its WS self-join may land a moment later).
     */
    private val hostChannels = ConcurrentHashMap.newKeySet<String>()
    /** "channelId|deviceId" of members the host cut off; media/floor dropped. */
    private val revokedMembers = ConcurrentHashMap.newKeySet<String>()
    /**
     * Authoritative per-channel key epoch. Starts at 1 and is bumped whenever a
     * member leaves or is removed, so departed members lose access to the
     * sender key used by the remaining group (forward secrecy on LAN).
     */
    private val channelEpochs = ConcurrentHashMap<String, Long>()
    private var engine: ApplicationEngine? = null
    private val startedAt = AtomicLong(0)

    private val _pendingJoins = MutableStateFlow<List<PendingJoin>>(emptyList())
    /** Join requests waiting for the host operator's decision. */
    val pendingJoins: StateFlow<List<PendingJoin>> = _pendingJoins.asStateFlow()

    private val _running = MutableStateFlow(false)
    /** Real server state for UI that must not drift from [isRunning]. */
    val running: StateFlow<Boolean> = _running.asStateFlow()

    @Volatile
    private var sharedChannels: List<ChannelListing> = emptyList()

    /** Channels offered to joining devices via GET /channels and the invite QR. */
    fun setChannels(channels: List<ChannelListing>) {
        sharedChannels = channels.distinctBy { it.id }
    }

    fun channels(): List<ChannelListing> = sharedChannels

    /**
     * LAN address of this device, for embedding in an invite QR. Picks the first
     * non-loopback IPv4 address, preferring the usual private ranges.
     */
    fun localEndpoint(): LocalHostInfo? {
        val addresses = runCatching {
            NetworkInterface.getNetworkInterfaces().toList()
                .asSequence()
                .filter { runCatching { it.isUp && !it.isVirtual && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.inetAddresses.toList().asSequence() }
                .filterIsInstance<Inet4Address>()
                .filterNot { it.isLoopbackAddress || it.isLinkLocalAddress }
                .mapNotNull { it.hostAddress }
                .toList()
        }.getOrDefault(emptyList())
        val preferred = addresses.firstOrNull { host ->
            host.startsWith("192.168.") || host.startsWith("10.") ||
                Regex("^172\\.(1[6-9]|2\\d|3[01])\\.").containsMatchIn(host)
        } ?: addresses.firstOrNull() ?: return null
        return LocalHostInfo("WakiTaki Host", preferred, if (boundPort > 0) boundPort else NSD_FALLBACK_PORT)
    }

    @Volatile
    var boundPort: Int = -1
        private set

    /**
     * Loopback endpoint for the host device itself.
     *
     * The hosting phone is not special on the wire: it joins its own server over
     * `127.0.0.1` exactly like a guest. Without this self-session it had no entry in
     * [sessions], so `hasJoined` was false, `floor.request` was rejected and
     * [handleBinary] dropped its audio — the host could hear nobody and speak never.
     */
    fun loopbackEndpoint(): LocalHostInfo? =
        if (boundPort > 0) LocalHostInfo("میزبان محلی", "127.0.0.1", boundPort) else null

    fun start(port: Int = NSD_FALLBACK_PORT): Result<Int> {
        if (engine != null) return Result.success(boundPort)
        return try {
            val server = embeddedServer(CIO, port = port, host = "0.0.0.0") { module() }
            server.start(wait = false)
            engine = server
            // CIO binds to the requested port; if taken, caller retries with 0
            boundPort = port
            startedAt.set(System.currentTimeMillis())
            _running.value = true
            Result.success(port)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun stop() {
        runCatching { engine?.stop(gracePeriodMillis = 500, timeoutMillis = 1000) }
        engine = null
        boundPort = -1
        sessions.clear()
        deviceChannels.clear()
        deviceBundles.clear()
        hostChannels.clear()
        deviceNames.clear()
        revokedMembers.clear()
        // channelEpochs is deliberately NOT cleared: epochs must stay monotonic
        // for the lifetime of this process. Clients keep their localEpoch forever
        // (it only ever moves forward), so resetting the relay to 1 on stop()
        // left the relay at epoch 1 while every client that had seen an epoch
        // bump stayed at epoch N — media dropped as `epoch_mismatch` and sender
        // keys rejected as "Stale sender-key epoch": one-way silence after a
        // host stop/start. A brand-new host process starts from a fresh map, and
        // clients adopt that authoritative epoch on `joined`.
        floor.reset()
        _pendingJoins.value = emptyList()
        _running.value = false
    }

    val isRunning: Boolean get() = engine != null

    private fun Application.module() {
        install(WebSockets)
        routing {
            get("/health") {
                val body = buildJsonObject {
                    put("status", "ok")
                    put("role", "local_host")
                    put("uptime_ms", System.currentTimeMillis() - startedAt.get())
                }.toString()
                call.respondText(body, ContentType.Application.Json)
            }
            get("/channels") {
                val body = buildJsonArray {
                    sharedChannels.forEach { channel ->
                        add(buildJsonObject {
                            put("id", channel.id)
                            put("name", channel.name)
                        })
                    }
                }.toString()
                call.respondText(body, ContentType.Application.Json)
            }
            /**
             * Approved member devices of one channel. Offline there is no prekey
             * directory, so a sender needs this list to know WHOM to hand its group
             * key to; without it the host could hold the floor but nobody could
             * decrypt its audio.
             */
            get("/channels/presence") {
                val channelId = call.request.queryParameters["channel_id"].orEmpty()
                if (channelId.isBlank()) {
                    call.respondText(buildJsonArray {}.toString(), ContentType.Application.Json)
                    return@get
                }
                val body = buildJsonArray {
                    rosterFor(channelId).forEach { member ->
                        add(buildJsonObject {
                            put("device_id", member.deviceId)
                            put("display_name", member.displayName)
                            put("host", member.host)
                        })
                    }
                }.toString()
                call.respondText(body, ContentType.Application.Json)
            }
            webSocket("/api/v1/ws") {
                val deviceId = call.request.queryParameters["device_id"] ?: ""
                if (deviceId.isBlank()) {
                    close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "missing device_id"))
                    return@webSocket
                }
                // A reconnect from the same device replaces its previous socket.
                // Close the old socket, and never let its `finally` wipe the new
                // session's channels/bundles/presence (compare-and-remove below).
                val previous = sessions.put(deviceId, this)
                if (previous != null && previous != this) {
                    runCatching { previous.close(CloseReason(1000, "replaced by newer session")) }
                }
                val joinGate = AtomicLong(0L)
                try {
                    for (frame in incoming) {
                        when (frame) {
                            is Frame.Text -> handleText(deviceId, frame.readText(), joinGate)
                            is Frame.Binary -> handleBinary(deviceId, frame.readBytes())
                            else -> Unit
                        }
                    }
                } catch (_: ClosedReceiveChannelException) {
                    // normal disconnect
                } finally {
                    if (sessions.remove(deviceId, this)) {
                        deviceChannels.remove(deviceId)
                        deviceBundles.remove(deviceId)
                        removePendingForDevice(deviceId)
                        handleDeviceLeft(deviceId)
                    }
                }
            }
        }
    }

    private suspend fun handleText(senderId: String, text: String, joinGate: AtomicLong? = null) {
        val obj = try {
            json.parseToJsonElement(text).jsonObject
        } catch (_: Exception) {
            return
        }
        val type = obj["type"]?.jsonPrimitive?.content ?: return
        val data = obj["data"]?.jsonObject ?: JsonObject(emptyMap())
        fun str(key: String): String = data[key]?.jsonPrimitive?.content ?: ""
        // Epochs arrive as JSON numbers; `content` keeps them readable as text too.
        fun long(key: String): Long? = data[key]?.jsonPrimitive?.content?.toLongOrNull()

        when (type) {
            "ping" -> sendTo(senderId, buildJsonObject {
                put("type", "pong")
                put("data", buildJsonObject {})
            }.toString())

            "join.request.decision" -> {
                // Reserved for a remote operator; the local UI uses approve()/deny().
                val requestId = str("request_id")
                if (str("approved").toBooleanStrictOrNull() == true) approve(requestId)
                else deny(requestId, "rejected by operator")
            }

            "join" -> {
                val channelId = str("channel_id")
                if (channelId.isBlank()) return
                val displayName = str("display_name").ifBlank { "مهمان" }
                deviceNames[senderId] = displayName
                if (ownDeviceId.isNotBlank() && senderId == ownDeviceId) {
                    // The operator's own device never waits for its own approval.
                    hostChannels.add(channelId)
                    acceptJoin(senderId, channelId)
                    return
                }
                val requestId = str("request_id")
                if (requestId.isBlank()) {
                    // Legacy clients (no approval protocol) keep working.
                    acceptJoin(senderId, channelId)
                } else {
                    val now = System.currentTimeMillis()
                    if (joinGate != null) {
                        val last = joinGate.get()
                        if (now - last < JOIN_RATE_LIMIT_MS) {
                            DiagLog.w(TAG, "join rate-limited from ${senderId.take(8)} (${now - last}ms since last)")
                            return
                        }
                        joinGate.set(now)
                    }
                    if (_pendingJoins.value.none { it.deviceId == senderId } &&
                        _pendingJoins.value.size >= MAX_PENDING_JOINS
                    ) {
                        DiagLog.w(TAG, "join queue full ($MAX_PENDING_JOINS) — dropping ${senderId.take(8)}")
                        return
                    }
                    val request = PendingJoin(
                        requestId = requestId,
                        deviceId = senderId,
                        displayName = displayName,
                        channelId = channelId,
                        channelName = str("channel_name").ifBlank {
                            sharedChannels.firstOrNull { it.id == channelId }?.name ?: "کانال محلی"
                        },
                    )
                    _pendingJoins.update { current ->
                        (current.filterNot { it.deviceId == senderId } + request).takeLast(MAX_PENDING_JOINS)
                    }
                    sendTo(
                        senderId,
                        buildJsonObject {
                            put("type", "join.pending")
                            put("data", buildJsonObject { put("request_id", requestId) })
                        }.toString(),
                    )
                    DiagLog.i(TAG, "join pending: device=${senderId.take(8)} channel=$channelId request=$requestId (waiting for host approval)")
                }
            }

            "floor.request" -> {
                val channelId = str("channel_id")
                if (isRevoked(channelId, senderId)) {
                    sendTo(senderId, floorDeniedJson(channelId, "revoked", "", null))
                    return
                }
                if (!hasJoined(senderId, channelId)) {
                    sendTo(senderId, floorDeniedJson(channelId, "not_approved", "", null))
                    return
                }
                val result = floor.request(channelId, senderId)
                if (result.granted) {
                    DiagLog.i(TAG, "floor GRANTED to ${senderId.take(8)} on $channelId")
                    val state = floor.state(channelId)
                    broadcastAll(grantedJson(channelId, senderId, state.leaseExpiresMs))
                    broadcastAll(floorEventJson(channelId, "speaking", senderId))
                } else {
                    DiagLog.i(TAG, "floor DENIED to ${senderId.take(8)} on $channelId reason=${result.reason} queue=${result.queuePosition}")
                    sendTo(
                        senderId,
                        floorDeniedJson(
                            channelId = channelId,
                            reason = result.reason ?: "busy",
                            holder = floor.state(channelId).holder.orEmpty(),
                            queuePosition = result.queuePosition?.takeIf { it > 0 },
                        ),
                    )
                }
            }

            "floor.release" -> {
                val channelId = str("channel_id")
                if (!hasJoined(senderId, channelId)) return
                val next = floor.release(channelId, senderId)
                broadcastAll(
                    buildJsonObject {
                        put("type", "floor.released")
                        put("data", buildJsonObject {
                            put("channel_id", channelId)
                            put("previous_holder", senderId)
                        })
                    }.toString(),
                )
                if (next != null) {
                    val state = floor.state(channelId)
                    broadcastAll(grantedJson(channelId, next, state.leaseExpiresMs))
                    broadcastAll(floorEventJson(channelId, "speaking", next))
                } else {
                    broadcastAll(floorEventJson(channelId, "idle", null))
                }
            }

            "leave" -> {
                // Explicit exit from a local group. Closing the socket used to be the
                // only way out, which left the host showing a ghost peer and holding
                // a floor lease for a device that was already gone.
                val channelId = str("channel_id")
                if (channelId.isBlank()) return
                leaveChannel(senderId, channelId)
            }

            "floor.override" -> {
                // admin/priority: host operator device may override (kept permissive locally)
                val channelId = str("channel_id")
                if (!hasJoined(senderId, channelId)) return
                floor.release(channelId, senderId)
                val result = floor.request(channelId, senderId)
                if (result.granted) {
                    val state = floor.state(channelId)
                    broadcastAll(grantedJson(channelId, senderId, state.leaseExpiresMs))
                }
            }

            "keys.envelope" -> {
                // Opaque pairwise-encrypted sender-key envelope: the host routes it
                // by recipient and never inspects the ciphertext (§2.2).
                //
                // The relay STAMPS the sender itself instead of forwarding the frame
                // verbatim. Receivers decode `sender_device_id` to build the event,
                // and the sender's own JSON never carried it — every relayed envelope
                // was dropped as malformed, no group key ever arrived, and media
                // stayed undecryptable ("connected but no audio" offline).
                val recipient = str("recipient_device_id")
                if (recipient.isBlank() || recipient == senderId) {
                    DiagLog.w(TAG, "keys.envelope DROPPED: bad recipient='$recipient' sender=${senderId.take(8)}")
                    return
                }
                val channelId = str("channel_id")
                // Only an approved member may hand keys to another member.
                if (channelId.isNotBlank() && !hasJoined(senderId, channelId)) {
                    DiagLog.w(TAG, "keys.envelope DROPPED: sender ${senderId.take(8)} not joined to $channelId")
                    return
                }
                val stamped = buildJsonObject {
                    put("type", "keys.envelope")
                    put("data", buildJsonObject {
                        put("channel_id", channelId)
                        put("sender_device_id", senderId)
                        put("recipient_device_id", recipient)
                        put("epoch", long("epoch") ?: 0L)
                        put("envelope", str("envelope"))
                    })
                }.toString()
                val targetOnline = sessions.containsKey(recipient)
                sendTo(recipient, stamped)
                DiagLog.i(
                    TAG,
                    "keys.envelope relayed ${senderId.take(8)} -> ${recipient.take(8)} channel=$channelId " +
                        "targetOnline=$targetOnline envBytes=${str("envelope").length}",
                )
            }

            "keys.bundle.publish" -> {
                // Public keys only; stored verbatim so any member can later request it.
                // The bundle is nested INSIDE `data` — reading it from the root object
                // silently stored nothing and every lookup answered found=false.
                val bundle = data["bundle"] as? JsonObject
                if (bundle != null) {
                    deviceBundles[senderId] = bundle
                    DiagLog.i(TAG, "bundle published by ${senderId.take(8)} (total stored=${deviceBundles.size})")
                } else {
                    DiagLog.w(TAG, "keys.bundle.publish WITHOUT bundle from ${senderId.take(8)}")
                }
            }

            "keys.bundle.request" -> {
                val target = str("device_id")
                val requestId = str("request_id")
                if (target.isBlank() || requestId.isBlank()) return
                val found = deviceBundles[target]
                DiagLog.i(TAG, "bundle request ${senderId.take(8)} -> ${target.take(8)} found=${found != null}")
                val offer = buildJsonObject {
                    put("type", "keys.bundle.offer")
                    put("data", buildJsonObject {
                        put("request_id", requestId)
                        put("device_id", target)
                        put("found", found != null)
                        if (found != null) put("bundle", found)
                    })
                }.toString()
                sendTo(senderId, offer)
            }

            "presence.update" -> {
                broadcastAllExcept(senderId, text)
            }

            else -> Unit // signaling.* could be relayed here for future WebRTC use
        }
    }

    private fun hasJoined(deviceId: String, channelId: String): Boolean {
        if (deviceChannels[deviceId]?.contains(channelId) == true) return true
        // The host device is a member through loopback; its WS self-join may not have
        // landed yet when the operator presses PTT straight after picking a channel.
        return ownDeviceId.isNotBlank() && deviceId == ownDeviceId && hostChannels.contains(channelId)
    }

    /**
     * Host operator picks [channelId] for this device. The UI follows up with a
     * loopback WS self-join (see [loopbackEndpoint]); this call makes the host an
     * approved member immediately so the roster, floor and media checks all agree.
     */
    fun joinAsHost(channelId: String): Result<Unit> {
        if (channelId.isBlank()) return Result.failure(IllegalArgumentException("شناسهٔ کانال نامعتبر است"))
        hostChannels.add(channelId)
        deviceChannels.computeIfAbsent(ownDeviceId) { ConcurrentHashMap.newKeySet() }.add(channelId)
        if (ownDeviceId.isNotBlank()) deviceNames[ownDeviceId] = ownDisplayName
        publishRoster(channelId)
        return Result.success(Unit)
    }

    /** Host operator leaves [channelId] (stops hosting / closes the channel). */
    fun leaveAsHost(channelId: String) {
        val wasHost = hostChannels.remove(channelId)
        deviceChannels[ownDeviceId]?.remove(channelId)
        floor.onDeviceLeft(ownDeviceId).forEach { (id, _) ->
            scope.launch { broadcastToChannel(id, floorEventJson(id, "idle", null)) }
        }
        if (wasHost) {
            // Guests must not be left on a dead PTT screen when the host closes the
            // group: tell them explicitly so they return to the offline hub with a
            // clear Persian notice (T3-2).
            val newEpoch = bumpEpoch(channelId)
            scope.launch {
                broadcastToChannel(channelId, channelEventJson(channelId, "channel_closed", "میزبان گروه را بست", epoch = newEpoch))
                publishRoster(channelId)
            }
        } else {
            publishRoster(channelId)
        }
    }

    /**
     * A guest explicitly left [channelId] (`leave` WS frame, T3-2). Remove its
     * membership, release any floor lease it held and refresh everyone's roster
     * so the host UI stops showing a ghost member.
     */
    private fun leaveChannel(deviceId: String, channelId: String) {
        val isSelfHost = ownDeviceId.isNotBlank() && deviceId == ownDeviceId
        val removed = deviceChannels[deviceId]?.remove(channelId) == true
        if (!removed && !(isSelfHost && hostChannels.contains(channelId))) return
        if (isSelfHost) hostChannels.remove(channelId)
        floor.onDeviceLeft(deviceId).forEach { (id, _) ->
            scope.launch { broadcastAll(floorEventJson(id, "idle", null)) }
        }
        val name = deviceNames[deviceId] ?: "عضو"
        val newEpoch = bumpEpoch(channelId)
        scope.launch {
            broadcastToChannel(channelId, channelEventJson(channelId, "member_left", name, deviceId, epoch = newEpoch))
            broadcastToChannel(channelId, epochRotatedEventJson(channelId, newEpoch))
            publishRoster(channelId)
        }
    }

    /** Channels this host device currently takes part in. */
    fun hostedChannels(): Set<String> = hostChannels.toSet()

    private fun acceptJoin(deviceId: String, channelId: String) {
        deviceChannels.computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }.add(channelId)
        val session = sessions[deviceId]
        DiagLog.i(TAG, "acceptJoin device=${deviceId.take(8)} channel=$channelId")
        scope.launch {
            session?.send(Frame.Text(joinedJson(channelId, deviceId)))
            // Everyone already in the channel must learn about the newcomer, and the
            // newcomer receives the roster above. Without this the room looks empty
            // and multi-user PTT silently degrades to a two-party call.
            broadcastToChannel(channelId, memberJoinedEventJson(channelId, deviceId))
            // Broadcast the FULL roster (device ids included): existing members —
            // the host in particular — need it as their sender-key distribution
            // target list. Without this push the host never learned about the
            // guest, built zero envelopes on press, and the guest stayed silent.
            publishRoster(channelId)
        }
    }

    /**
     * Approved members of [channelId], including this host device only when the
     * operator actually took part in that channel. Listing the host unconditionally
     * made every guest see a member who could not be heard.
     */
    private fun rosterFor(channelId: String): List<PresentMember> {
        val members = mutableListOf<PresentMember>()
        if (ownDeviceId.isNotBlank() && (hostChannels.contains(channelId) || sessions.containsKey(ownDeviceId))) {
            members += PresentMember(ownDeviceId, ownDisplayName, host = true)
        }
        deviceChannels.forEach { (deviceId, channels) ->
            if (deviceId == ownDeviceId) return@forEach
            if (!channels.contains(channelId)) return@forEach
            if (isRevoked(channelId, deviceId)) return@forEach
            members += PresentMember(deviceId, deviceNames[deviceId] ?: "مهمان")
        }
        return members.distinctBy { it.deviceId }
    }

    /** Broadcast the current roster to everyone in [channelId], host included. */
    private fun publishRoster(channelId: String) {
        scope.launch {
            val roster = rosterFor(channelId)
            DiagLog.i(TAG, "publishRoster channel=$channelId members=${roster.map { it.deviceId.take(8) }}")
            broadcastToChannel(channelId, rosterJson(channelId, roster))
        }
    }

    private fun revocationKey(channelId: String, deviceId: String) = "$channelId|$deviceId"

    private fun isRevoked(channelId: String, deviceId: String): Boolean =
        revokedMembers.contains(revocationKey(channelId, deviceId))

    /**
     * Host operator cuts a member off. Media and floor requests from that device are
     * dropped until [restore], and it is removed from every other member's roster.
     */
    fun revoke(channelId: String, deviceId: String, reason: String = "قطع شد توسط میزبان"): Result<Unit> {
        if (deviceId.isBlank()) return Result.failure(IllegalArgumentException("شناسهٔ دستگاه نامعتبر است"))
        revokedMembers.add(revocationKey(channelId, deviceId))
        // Drop the held floor so a revoked speaker cannot keep the channel busy.
        floor.onDeviceLeft(deviceId).forEach { (id, _) ->
            scope.launch { broadcastToChannel(id, floorEventJson(id, "idle", null)) }
        }
        deviceChannels[deviceId]?.remove(channelId)
        val newEpoch = bumpEpoch(channelId)
        scope.launch {
            sendTo(
                deviceId,
                buildJsonObject {
                    put("type", "member.revoked")
                    put("data", buildJsonObject {
                        put("channel_id", channelId)
                        put("reason", reason)
                    })
                }.toString(),
            )
            // Remaining members must rotate sender keys immediately: the cut-off
            // device still knows the previous epoch's keys.
            broadcastToChannel(channelId, epochRotatedEventJson(channelId, newEpoch))
        }
        publishRoster(channelId)
        return Result.success(Unit)
    }

    /** Host operator restores a member previously cut off by [revoke]. */
    fun restore(channelId: String, deviceId: String): Result<Unit> {
        if (deviceId.isBlank()) return Result.failure(IllegalArgumentException("شناسهٔ دستگاه نامعتبر است"))
        val removed = revokedMembers.remove(revocationKey(channelId, deviceId))
        if (!removed) return Result.failure(IllegalArgumentException("این عضو قبلاً قطع نشده بود"))
        // Only re-admit a device that still holds an open socket on the channel.
        val session = sessions[deviceId]
            ?: return Result.failure(IllegalStateException("دستگاه در دسترس نیست"))
        deviceChannels.computeIfAbsent(deviceId) { ConcurrentHashMap.newKeySet() }.add(channelId)
        scope.launch {
            runCatching {
                session.send(
                    Frame.Text(
                        buildJsonObject {
                            put("type", "member.restored")
                            put("data", buildJsonObject { put("channel_id", channelId) })
                        }.toString(),
                    ),
                )
                session.send(Frame.Text(joinedJson(channelId, deviceId)))
            }
            broadcastToChannel(channelId, memberJoinedEventJson(channelId, deviceId))
        }
        publishRoster(channelId)
        return Result.success(Unit)
    }

    /** Members currently allowed in [channelId] (host UI shows this list). */
    fun present(channelId: String): List<PresentMember> = rosterFor(channelId)

    /** Devices the host has cut off from [channelId], so the UI can offer "restore". */
    fun revokedIn(channelId: String): List<String> = revokedMembers.mapNotNull { key ->
        val parts = key.split("|", limit = 2)
        if (parts.size == 2 && parts[0] == channelId) parts[1] else null
    }

    /** Host operator accepts a pending request. */
    fun approve(requestId: String): Result<Unit> {
        var removed: PendingJoin? = null
        _pendingJoins.update { list ->
            removed = list.firstOrNull { it.requestId == requestId }
            list.filterNot { it.requestId == requestId }
        }
        val request = removed ?: return Result.failure(IllegalArgumentException("درخواست یافت نشد"))
        DiagLog.i(TAG, "APPROVED join request=$requestId device=${request.deviceId.take(8)} channel=${request.channelId}")
        acceptJoin(request.deviceId, request.channelId)
        scope.launch {
            sendTo(
                request.deviceId,
                buildJsonObject {
                    put("type", "join.approved")
                    put("data", buildJsonObject {
                        put("channel_id", request.channelId)
                        put("request_id", request.requestId)
                    })
                }.toString(),
            )
            broadcastAll(channelEventJson(request.channelId, "member_joined", request.displayName))
        }
        return Result.success(Unit)
    }

    /** Host operator rejects a pending request. */
    fun deny(requestId: String, reason: String = "رد شد توسط میزبان"): Result<Unit> {
        var removed: PendingJoin? = null
        _pendingJoins.update { list ->
            removed = list.firstOrNull { it.requestId == requestId }
            list.filterNot { it.requestId == requestId }
        }
        val request = removed ?: return Result.failure(IllegalArgumentException("درخواست یافت نشد"))
        scope.launch {
            sendTo(
                request.deviceId,
                buildJsonObject {
                    put("type", "join.denied")
                    put("data", buildJsonObject {
                        put("channel_id", request.channelId)
                        put("reason", reason)
                    })
                }.toString(),
            )
        }
        return Result.success(Unit)
    }

    private fun removePendingForDevice(deviceId: String) {
        _pendingJoins.update { list -> list.filterNot { it.deviceId == deviceId } }
    }

    private suspend fun handleBinary(senderId: String, bytes: ByteArray) {
        // Parse ONLY the plaintext header (epoch|sender|seq); the ciphertext is opaque.
        // Authorization: only an APPROVED member holding the floor may transmit (§6).
        DiagLog.tick(TP_IN, bytes.size)
        val packet = try {
            MediaPacketCodec.decode(bytes)
        } catch (e: Exception) {
            DiagLog.tick(TP_DROP, bytes.size)
            if (DiagLog.shouldLog("host_bin_bad", first = 3, every = 100)) {
                DiagLog.w(TAG, "media DROPPED: undecodable ${bytes.size}B frame from ${senderId.take(8)}")
            }
            return
        }
        if (packet.sender.value != senderId) {
            if (DiagLog.shouldLog("host_bin_sender", first = 3, every = 100)) {
                DiagLog.w(TAG, "media DROPPED: header sender ${packet.sender.value.take(8)} != socket ${senderId.take(8)}")
            }
            return
        }

        // Channels this SENDER legitimately belongs to. `hostChannels` is only added
        // for the host device: adding it for everyone made every guest look like a
        // member of the host's channels, which broke the recipient filter below.
        val isHostDevice = ownDeviceId.isNotBlank() && senderId == ownDeviceId
        val senderChannels = buildSet {
            addAll(deviceChannels[senderId].orEmpty())
            if (isHostDevice) addAll(hostChannels)
        }
        if (senderChannels.isEmpty()) {
            if (DiagLog.shouldLog("host_bin_nochan", first = 3, every = 100)) {
                DiagLog.w(TAG, "media DROPPED: sender ${senderId.take(8)} has no joined channel")
            }
            return
        }
        val allowedChannels = senderChannels.filterNot { isRevoked(it, senderId) }
        // A revoked member's media never reaches the group.
        if (allowedChannels.isEmpty()) return
        // Stale-epoch ciphertext is never relayed: after a member leaves/removed
        // the host bumps the epoch, so the departed member's old key and any
        // captured frames are useless.
        val epoch = packet.epoch.toLong()
        val reachable = allowedChannels.filter { epochFor(it) == epoch }
        if (reachable.isEmpty()) {
            if (DiagLog.shouldLog("host_bin_epoch", first = 3, every = 100)) {
                DiagLog.w(TAG, "media DROPPED: epoch $epoch mismatch from ${senderId.take(8)} (current ${allowedChannels.map { epochFor(it) }})")
            }
            return
        }

        // Floor authorization: the sender must hold the floor on at least one of the
        // channels it is sending on. The previous check asked whether the sender held
        // ANY floor anywhere (`containsValue`), so a packet arriving a beat after the
        // lease was released — or on a second channel — was silently discarded.
        val heldChannels = floor.holders()
            .filterValues { it == senderId }
            .keys
        if (heldChannels.none { it in reachable }) {
            if (DiagLog.shouldLog("host_bin_nofloor", first = 3, every = 100)) {
                DiagLog.w(
                    TAG,
                    "media DROPPED: sender ${senderId.take(8)} holds floor on $heldChannels, sends on $reachable",
                )
            }
            return
        }

        // Renew the lease on every authorized media packet (§4 audio-activity
        // heartbeat). Without this, a continuous transmission lasting longer
        // than LEASE_TTL_MS lost its floor mid-sentence even though the speaker
        // was actively talking, and the host stopped relaying at 60 s.
        heldChannels.filter { it in reachable }.forEach { floor.renewLease(it, senderId) }

        val deliverable = reachable.toSet()
        val recipients = sessions.entries
            .filter { it.key != senderId }
            .filter { (recipientChannels(it.key) intersect deliverable).isNotEmpty() }
        recipients.forEach { runCatching { it.value.send(Frame.Binary(true, bytes)) } }
        // Counted unconditionally: the old rate-limited "RELAYED" line only printed
        // once per 100 packets, which made a 50 fps stream look like 1 packet/2 s.
        // This register is the ground truth for "did the host actually fan out".
        val relayStat = DiagLog.tick(TP_RELAY)
        if (relayStat.total <= 3 || DiagLog.tickSampled(TP_RELAY, 5_000)) {
            DiagLog.i(
                TAG,
                "media RELAYED seq=${packet.sequence} epoch=${packet.epoch} ${senderId.take(8)} -> " +
                    "${recipients.map { it.key.take(8) }} (${bytes.size}B) " +
                    "total=${relayStat.total} lastSecond=${relayStat.lastSecond}/s peak=${relayStat.peakPerSecond}/s",
            )
        }
        if (recipients.isEmpty() && DiagLog.shouldLog("host_bin_norecip", first = 3, every = 100)) {
            DiagLog.w(TAG, "media dropped: NO recipients for ${senderId.take(8)} on $deliverable")
        }
    }

    /** Channels [deviceId] is a member of, counting the host device's own picks. */
    private fun recipientChannels(deviceId: String): Set<String> {
        val joined = deviceChannels[deviceId].orEmpty().toSet()
        return if (ownDeviceId.isNotBlank() && deviceId == ownDeviceId) joined + hostChannels else joined
    }

    private suspend fun handleDeviceLeft(deviceId: String) {
        floor.onDeviceLeft(deviceId).forEach { (channelId, _) ->
            broadcastAll(floorEventJson(channelId, "idle", null))
        }
        broadcastAll(
            buildJsonObject {
                put("type", "presence.update")
                put("data", buildJsonObject {
                    put("channel_id", "")
                    put("device_id", deviceId)
                    put("state", "offline")
                })
            }.toString(),
        )
    }

    private fun floorDeniedJson(channelId: String, reason: String, holder: String, queuePosition: Int?) =
        buildJsonObject {
            put("type", "floor.denied")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("reason", reason)
                if (holder.isBlank()) put("holder_device_id", JsonNull) else put("holder_device_id", holder)
                if (queuePosition != null && queuePosition > 0) {
                    put("queue_position", queuePosition)
                } else {
                    put("queue_position", JsonNull)
                }
            })
        }.toString()

    private fun grantedJson(channelId: String, holder: String, leaseExpiresMs: Long) =
        buildJsonObject {
            put("type", "floor.granted")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("holder_device_id", holder)
                put("lease_expires_ms", leaseExpiresMs)
            })
        }.toString()

    private fun floorEventJson(channelId: String, state: String, holder: String?) =
        buildJsonObject {
            put("type", "floor.event")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("state", state)
                if (holder == null) put("holder_device_id", JsonNull) else put("holder_device_id", holder)
            })
        }.toString()

    private fun epochFor(channelId: String): Long = channelEpochs.computeIfAbsent(channelId) { 1L }

    private fun bumpEpoch(channelId: String): Long =
        channelEpochs.compute(channelId) { _, previous -> (previous ?: 1L) + 1L }!!

    private fun joinedJson(channelId: String, deviceId: String) =
        buildJsonObject {
            put("type", "joined")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("device_id", deviceId)
                put("epoch", epochFor(channelId))
                put("present", rosterArray(channelId))
            })
        }.toString()

    private fun rosterJson(channelId: String, roster: List<PresentMember>) =
        buildJsonObject {
            put("type", "presence.roster")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("present", rosterArray(roster))
            })
        }.toString()

    private fun rosterArray(channelId: String) = rosterArray(rosterFor(channelId))

    private fun rosterArray(roster: List<PresentMember>) = buildJsonArray {
        roster.forEach { member ->
            add(
                buildJsonObject {
                    put("device_id", member.deviceId)
                    put("display_name", member.displayName)
                    put("host", member.deviceId == ownDeviceId)
                },
            )
        }
    }

    private fun memberJoinedEventJson(channelId: String, deviceId: String) = channelEventJson(
        channelId,
        "member_joined",
        deviceNames[deviceId] ?: "مهمان",
        deviceId,
    )

    private fun channelEventJson(
        channelId: String,
        event: String,
        detail: String,
        deviceId: String = "",
        epoch: Long? = null,
    ) =
        buildJsonObject {
            put("type", "channel.event")
            put("data", buildJsonObject {
                put("channel_id", channelId)
                put("event", event)
                put("detail", detail)
                if (deviceId.isNotBlank()) put("device_id", deviceId)
                if (epoch != null) put("epoch", epoch)
            })
        }.toString()

    private fun epochRotatedEventJson(channelId: String, epoch: Long) =
        channelEventJson(channelId, "epoch_rotated", "", epoch = epoch)

    private suspend fun sendTo(deviceId: String, text: String) {
        sessions[deviceId]?.send(Frame.Text(text))
    }

    private suspend fun broadcastAll(text: String) {
        sessions.values.forEach { runCatching { it.send(Frame.Text(text)) } }
    }

    private suspend fun broadcastAllExcept(deviceId: String, text: String) {
        sessions.entries.filter { it.key != deviceId }.forEach { runCatching { it.value.send(Frame.Text(text)) } }
    }

    /** Send [text] to every device currently joined to [channelId] (host included). */
    private suspend fun broadcastToChannel(channelId: String, text: String) {
        sessions.forEach { (deviceId, session) ->
            val inChannel = deviceChannels[deviceId]?.contains(channelId) == true ||
                deviceId == ownDeviceId
            if (inChannel) runCatching { session.send(Frame.Text(text)) }
        }
    }

    companion object {
        const val NSD_FALLBACK_PORT = 53317
        const val MAX_PENDING_JOINS = 50
        const val JOIN_RATE_LIMIT_MS = 2_000L
        private const val TAG = "Host"

        /** Counted register of packets the host actually fanned out to at least one peer. */
        const val TP_RELAY = "media.relay"
        /** Packets that reached [handleBinary] at all, before any authorization check. */
        const val TP_IN = "media.host.in"
        /** Packets the host refused (no channel / no floor / revoked / bad header). */
        const val TP_DROP = "media.host.dropped"
    }
}
