package com.securetalk.core.network

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.MediaPacketCodec
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.common.protocol.WsProtocol
import com.securetalk.core.network.localhost.LocalHostServer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * End-to-end tests for the two offline relay defects that made a connected
 * session silent, run against a REAL [LocalHostServer] on loopback.
 *
 * 1. `keys.envelope` used to be forwarded verbatim. The sender's own frame has no
 *    `sender_device_id`, so [WsProtocol.decode] turned it into `null` and every
 *    group key was dropped — receivers could never decrypt media.
 * 2. `handleBinary` authorized media with `floor.holders().containsValue(sender)`,
 *    i.e. the sender holding a floor on ANY channel. A member without the floor
 *    could still transmit, and a legitimate packet on a second channel was lost.
 */
class LocalHostServerRelayTest {

    private companion object {
        // MediaPacketCodec requires real UUID strings (32 hex chars) for the header.
        const val HOST_ID = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
        const val GUEST_A = "11111111-1111-4111-8111-111111111111"
        const val GUEST_B = "22222222-2222-4222-8222-222222222222"
        const val GUEST_C = "33333333-3333-4333-8333-333333333333"
        const val CHANNEL = "channel-offline-1"
        const val NO_FRAME_WINDOW_MS = 700L
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private lateinit var server: LocalHostServer
    private val clients = mutableListOf<WsClient>()
    private var port = 0

    @Before
    fun setUp() {
        server = LocalHostServer(scope, ownDeviceId = HOST_ID, ownDisplayName = "میزبان")
        server.setChannels(listOf(LocalHostServer.ChannelListing(CHANNEL, "کانال آزمایشی")))
        port = freePort()
        val started = server.start(port)
        assertTrue("server failed to start: ${started.exceptionOrNull()}", started.isSuccess)
    }

    @After
    fun tearDown() {
        clients.forEach { runCatching { it.close() } }
        runCatching { server.stop() }
        scope.cancel()
    }

    @Test
    fun `relayed key envelope carries the host stamped sender`() {
        val sender = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        val recipient = connect(GUEST_B).also { it.joinAndWait(CHANNEL) }

        val envelopeBytes = byteArrayOf(9, 8, 7, 6, 5)
        sender.send(
            WsProtocol.encode(
                WsCommand.KeyEnvelopeRelay(
                    channelId = ChannelId(CHANNEL),
                    recipient = DeviceId(GUEST_B),
                    epoch = 7L,
                    envelopeBase64 = java.util.Base64.getEncoder().encodeToString(envelopeBytes),
                ),
            ),
        )

        val relayed = recipient.awaitText(timeoutMs = 4_000) { it.contains("\"keys.envelope\"") }
        assertNotNull("no keys.envelope reached the recipient", relayed)

        val event = WsProtocol.decode(relayed!!)
        assertTrue("decoded to $event instead of KeyEnvelopeReceived", event is WsEvent.KeyEnvelopeReceived)
        event as WsEvent.KeyEnvelopeReceived
        // The stamp is the whole point: the origin frame never carried it.
        assertEquals(GUEST_A, event.senderDeviceId.value)
        assertEquals(CHANNEL, event.channelId.value)
        assertEquals(7L, event.epoch)
        assertTrue(envelopeBytes.contentEquals(event.envelope))
    }

    @Test
    fun `member leave bumps epoch and stale epoch media is never relayed`() {
        val speaker = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        val listener = connect(GUEST_B).also { it.joinAndWait(CHANNEL) }
        val leaver = connect(GUEST_C).also { it.joinAndWait(CHANNEL) }

        speaker.send(WsProtocol.encode(WsCommand.FloorRequest(ChannelId(CHANNEL))))
        assertNotNull("speaker never got the floor", speaker.awaitText(4_000) { it.contains("\"floor.granted\"") })

        speaker.sendMedia(byteArrayOf(9, 9, 9), sequence = 1, epoch = 1)
        assertNotNull("epoch-1 frame should relay", listener.awaitBinary(4_000))

        leaver.send(WsProtocol.encode(WsCommand.Leave(ChannelId(CHANNEL))))
        val epochText = listener.awaitText(4_000) { it.contains("\"epoch_rotated\"") }
        assertNotNull("remaining members must be told the new epoch", epochText)
        val epochEvent = WsProtocol.decode(epochText!!)
        assertTrue("expected ChannelEvent, got $epochEvent", epochEvent is WsEvent.ChannelEvent)
        epochEvent as WsEvent.ChannelEvent
        assertEquals(2L, epochEvent.epoch)

        // A captured/stale frame from the old epoch must not cross the host.
        speaker.sendMedia(byteArrayOf(1, 1, 1), sequence = 2, epoch = 1)
        assertEquals(null, listener.awaitBinary(600))

        // The new epoch is relayed normally.
        speaker.sendMedia(byteArrayOf(2, 2, 2), sequence = 3, epoch = 2)
        val fresh = listener.awaitBinary(4_000)
        assertNotNull("epoch-2 frame should relay", fresh)
        assertEquals(2, MediaPacketCodec.decode(fresh!!).epoch)
    }

    @Test
    fun `epoch stays monotonic across host stop and restart`() {
        // Regression for one-way audio: LocalHostServer.stop() used to clear
        // channelEpochs, so a host stop/start silently dropped the relay back to
        // epoch 1 while every client kept its localEpoch at 2+ — every frame was
        // then dropped as epoch_mismatch and sender-key envelopes rejected.
        val first = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        connect(GUEST_B).also { it.joinAndWait(CHANNEL) }
        val leaver = connect(GUEST_C).also { it.joinAndWait(CHANNEL) }

        leaver.send(WsProtocol.encode(WsCommand.Leave(ChannelId(CHANNEL))))
        assertNotNull("leave must bump epoch to 2", first.awaitText(4_000) { it.contains("\"epoch_rotated\"") })

        // Host stops (engine shut down, in-memory session maps cleared) and restarts.
        clients.forEach { runCatching { it.close() } }
        clients.clear()
        server.stop()
        server.setChannels(listOf(LocalHostServer.ChannelListing(CHANNEL, "کانال آزمایشی")))
        port = freePort()
        val restarted = server.start(port)
        assertTrue("server failed to restart: ${restarted.exceptionOrNull()}", restarted.isSuccess)

        val rejoined = connect(GUEST_C)
        rejoined.send(
            WsProtocol.encode(
                WsCommand.Join(channelId = ChannelId(CHANNEL), deviceId = DeviceId(GUEST_C), displayName = GUEST_C),
            ),
        )
        val joinedText = rejoined.awaitText(4_000) { it.contains("\"joined\"") }
        assertNotNull("rejoined client never received joined", joinedText)
        val joined = WsProtocol.decode(joinedText!!)
        assertTrue("decoded to $joined instead of Joined", joined is WsEvent.Joined)
        assertEquals(
            "relay epoch fell back after host restart; clients at epoch 2+ would be dropped",
            2L,
            (joined as WsEvent.Joined).epoch,
        )
    }

    @Test
    fun `media is relayed only from the floor holder`() {
        val speaker = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        val listener = connect(GUEST_B).also { it.joinAndWait(CHANNEL) }
        val gateCrasher = connect(GUEST_C).also { it.joinAndWait(CHANNEL) }

        // A takes the floor, so its audio must reach B.
        speaker.send(WsProtocol.encode(WsCommand.FloorRequest(ChannelId(CHANNEL))))
        assertNotNull("speaker never got the floor", speaker.awaitText(4_000) { it.contains("\"floor.granted\"") })

        speaker.sendMedia(payload = byteArrayOf(1, 2, 3, 4), sequence = 1)
        val delivered = listener.awaitBinary(4_000)
        assertNotNull("floor holder's audio was not relayed", delivered)
        assertEquals(GUEST_A, MediaPacketCodec.decode(delivered!!).sender.value)

        // Drain anything still in flight before the negative case.
        listener.awaitBinary(300)

        // C never requested the floor: its packet must be dropped.
        gateCrasher.sendMedia(payload = byteArrayOf(5, 6, 7, 8), sequence = 2)
        assertEquals(
            "media from a non-holder was relayed",
            null,
            listener.awaitBinary(NO_FRAME_WINDOW_MS),
        )
    }

    @Test
    fun `floor holder audio does not leak to another channel`() {
        val speaker = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        val outsider = connect(GUEST_B).also { it.joinAndWait("channel-offline-2") }

        speaker.send(WsProtocol.encode(WsCommand.FloorRequest(ChannelId(CHANNEL))))
        assertNotNull(speaker.awaitText(4_000) { it.contains("\"floor.granted\"") })

        speaker.sendMedia(payload = byteArrayOf(11, 12), sequence = 3)

        assertEquals(
            "media crossed into a channel the recipient never joined",
            null,
            outsider.awaitBinary(NO_FRAME_WINDOW_MS),
        )
    }

    @Test
    fun `published prekey bundle round-trips through the relay`() {
        val publisher = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        val requester = connect(GUEST_B).also { it.joinAndWait(CHANNEL) }

        val bundle = com.securetalk.core.common.model.PreKeyBundleData(
            deviceId = DeviceId(GUEST_A),
            identitySigningPub = byteArrayOf(1, 2, 3),
            signedPrekeyPub = byteArrayOf(4, 5, 6),
            prekeySignature = byteArrayOf(7, 8),
            identityEd25519Pub = byteArrayOf(9, 10),
        )
        publisher.send(WsProtocol.encode(WsCommand.BundlePublish(DeviceId(GUEST_A), bundle)))

        // BundlePublish (on publisher's socket) and BundleRequest (on requester's
        // socket) are processed concurrently by the server; without an ack for the
        // publish, a request that lands first legitimately gets found=false.
        // Retry briefly until the publish is visible, using fresh request ids.
        var offer: WsEvent.BundleOffer? = null
        val publishDeadline = System.currentTimeMillis() + 4_000
        var attempt = 0
        while (System.currentTimeMillis() < publishDeadline) {
            attempt++
            val reqId = "req-1-$attempt"
            requester.send(WsProtocol.encode(WsCommand.BundleRequest(reqId, DeviceId(GUEST_A))))
            val text = requester.awaitText(2_000) {
                it.contains("\"keys.bundle.offer\"") && it.contains(reqId)
            }
            if (text != null) {
                val decoded = WsProtocol.decode(text)
                assertTrue("decoded to $decoded instead of BundleOffer", decoded is WsEvent.BundleOffer)
                val candidate = decoded as WsEvent.BundleOffer
                if (candidate.found) {
                    offer = candidate
                    break
                }
            }
        }
        assertNotNull("bundle never became visible after publish", offer)
        offer!!
        val echoed = offer.bundle
        assertNotNull(echoed)
        // Fields must survive the relay byte-exact: a corrupted key breaks X3DH.
        assertTrue(echoed!!.identitySigningPub.contentEquals(byteArrayOf(1, 2, 3)))
        assertTrue(echoed.signedPrekeyPub.contentEquals(byteArrayOf(4, 5, 6)))
        assertTrue(echoed.prekeySignature.contentEquals(byteArrayOf(7, 8)))
        assertTrue(echoed.identityEd25519Pub!!.contentEquals(byteArrayOf(9, 10)))
        assertEquals(GUEST_A, echoed.deviceId.value)

        // An unknown device must fail FAST (found=false), not hang the sender.
        requester.send(WsProtocol.encode(WsCommand.BundleRequest("req-2", DeviceId(GUEST_C))))
        val missing = WsProtocol.decode(requester.awaitText(4_000) { it.contains("\"req-2\"") } ?: "")
        assertTrue("decoded to $missing instead of BundleOffer", missing is WsEvent.BundleOffer)
        assertTrue("missing device must answer found=false", (missing as WsEvent.BundleOffer).found.not() || missing.bundle == null)
    }

    @Test
    fun `joining member triggers a roster broadcast carrying every device id`() {
        // Regression: acceptJoin sent `joined` only to the newcomer and never
        // broadcast `presence.roster`, so the host (and every earlier member)
        // never learned the new device id — their sender-key distribution list
        // stayed empty and the newcomer heard nothing.
        val first = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }

        val second = connect(GUEST_B).also { it.joinAndWait(CHANNEL) }

        val rosterText = first.awaitText(4_000) {
            it.contains("\"presence.roster\"") && it.contains(GUEST_B)
        }
        assertNotNull("no presence.roster carrying the newcomer reached the existing member", rosterText)
        val event = WsProtocol.decode(rosterText!!)
        assertTrue("decoded to $event instead of RosterUpdated", event is WsEvent.RosterUpdated)
        event as WsEvent.RosterUpdated
        assertEquals(CHANNEL, event.channelId.value)
        val ids = event.present.map { it.deviceId.value }
        assertTrue("roster must contain the earlier member A: $ids", ids.contains(GUEST_A))
        assertTrue("roster must contain the newcomer B: $ids", ids.contains(GUEST_B))
        assertTrue("second client must also receive its own joined event", second.isOpen())
    }

    @Test
    fun `replacement socket keeps new session membership and bundles`() {
        val first = connect(GUEST_A).also { it.joinAndWait(CHANNEL) }
        first.send(
            """{"type":"keys.bundle.publish","data":{"bundle":{"marker":"alive"}}}""",
        )
        // Let the host process the publish before opening the replacement socket.
        val requester = connect(GUEST_B)
        requester.send(WsProtocol.encode(WsCommand.BundleRequest("pre-req", DeviceId(GUEST_A))))
        assertNotNull(
            "precondition: bundle was stored before replacement",
            requester.awaitText(4_000) { it.contains("\"pre-req\"") && it.contains("\"found\":true") },
        )

        val second = connect(GUEST_A)
        // Wait for the host to close the superseded first socket and run its finally.
        Thread.sleep(600)
        assertTrue("new socket must remain connected after old socket closes", second.isOpen())

        // Old socket's `finally` must NOT have removed deviceBundles for GUEST_A.
        requester.send(WsProtocol.encode(WsCommand.BundleRequest("post-req", DeviceId(GUEST_A))))
        assertNotNull(
            "old socket's finally wiped the replacement session's bundle",
            requester.awaitText(4_000) { it.contains("\"post-req\"") && it.contains("\"found\":true") },
        )

        // A2 must still be authorized on the channel (deviceChannels NOT wiped by
        // the old socket's finally block), so floor requests work immediately.
        second.send(WsProtocol.encode(WsCommand.FloorRequest(ChannelId(CHANNEL))))
        val floorReply = second.awaitText(4_000) {
            it.contains("\"floor.granted\"") || it.contains("\"floor.denied\"")
        }
        assertNotNull("replacement socket got no floor answer", floorReply)
        assertTrue("replacement socket lost channel membership: $floorReply", floorReply!!.contains("\"floor.granted\""))
    }

    @Test
    fun `unapproved floor denial sends null queue position not minus one`() {
        // Connect WITHOUT joining: floor.request must be denied `not_approved`
        // with queue_position=null (never -1, which queued clients for 30 s).
        val outsider = connect(GUEST_C)
        outsider.send(WsProtocol.encode(WsCommand.FloorRequest(ChannelId(CHANNEL))))
        val deniedText = outsider.awaitText(4_000) { it.contains("\"floor.denied\"") }
        assertNotNull("expected floor.denied", deniedText)
        val event = WsProtocol.decode(deniedText!!)
        assertTrue("decoded to $event instead of FloorDenied", event is WsEvent.FloorDenied)
        event as WsEvent.FloorDenied
        assertEquals("not_approved", event.reason)
        assertEquals(null, event.queuePosition)
    }

    @Test
    fun `burst join requests obey rate limit and stay consistent`() {
        val joiner = connect(GUEST_B)
        // Two `join` frames with request_ids from the SAME socket within 2 s:
        // only the first becomes a pending request (per-socket rate limit).
        fun joinFrame(reqId: String) = buildString {
            append("{\"type\":\"join\",\"data\":{\"channel_id\":\"$CHANNEL\"")
            append(",\"display_name\":\"مهمان تست\"")
            append(",\"request_id\":\"$reqId\"}}")
        }
        joiner.send(joinFrame("req-a"))
        joiner.send(joinFrame("req-b"))
        val deadline = System.currentTimeMillis() + 3_000
        while (System.currentTimeMillis() < deadline && server.pendingJoins.value.isEmpty()) {
            Thread.sleep(30)
        }
        Thread.sleep(200)
        val list = server.pendingJoins.value
        assertEquals("same-socket join spam must be rate limited to 1", 1, list.size)
        assertEquals("req-a", list.first().requestId)

        // Approving then immediately approving again must fail cleanly, not
        // double-add or crash (atomic update removal).
        assertTrue(server.approve(list.first().requestId).isSuccess)
        assertTrue(server.approve(list.first().requestId).isFailure)
        assertEquals(0, server.pendingJoins.value.size)
    }

    // ---------------------------------------------------------------- helpers

    private fun freePort(): Int = ServerSocket(0).use { it.localPort }

    private fun connect(deviceId: String): WsClient {
        val client = WsClient(deviceId)
        clients += client
        return client
    }

    /** Thin OkHttp WS wrapper: OkHttp is already an `api` dependency of this module. */
    private inner class WsClient(private val deviceId: String) {
        private val http = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        private val texts = LinkedBlockingQueue<String>()
        private val binaries = LinkedBlockingQueue<ByteArray>()
        private lateinit var socket: WebSocket

        init {
            val opened = CountDownLatch(1)
            val request = Request.Builder()
                .url("ws://127.0.0.1:$port/api/v1/ws?device_id=$deviceId")
                .build()
            socket = http.newWebSocket(
                request,
                object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        opened.countDown()
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        texts.offer(text)
                    }

                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                        binaries.offer(bytes.toByteArray())
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        opened.countDown()
                    }
                },
            )
            assertTrue("WS for $deviceId never opened", opened.await(5, TimeUnit.SECONDS))
        }

        fun joinAndWait(channelId: String) {
            send(
                WsProtocol.encode(
                    WsCommand.Join(channelId = ChannelId(channelId), deviceId = DeviceId(deviceId), displayName = deviceId),
                ),
            )
            // Legacy join (no request_id) is approved immediately; `joined` proves
            // deviceChannels was populated, which every later check depends on.
            assertNotNull("$deviceId was never accepted", awaitText(4_000) { it.contains("\"joined\"") })
        }

        fun send(text: String) {
            assertTrue("could not send text", socket.send(text))
        }

        fun isOpen(): Boolean = socket.send("""{"type":"ping","data":{}}""")

        fun sendMedia(payload: ByteArray, sequence: Long, epoch: Int = 1) {
            val packet = MediaPacket(
                epoch = epoch,
                sender = DeviceId(deviceId),
                sequence = sequence,
                payload = payload,
            )
            assertTrue("could not send media", socket.send(MediaPacketCodec.encode(packet).toByteString()))
        }

        /** First text frame matching [predicate] within [timeoutMs], else null. */
        fun awaitText(timeoutMs: Long, predicate: (String) -> Boolean): String? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                val next = texts.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
                if (predicate(next)) return next
            }
        }

        fun awaitBinary(timeoutMs: Long): ByteArray? =
            binaries.poll(timeoutMs, TimeUnit.MILLISECONDS)

        fun close() {
            runCatching { socket.close(1000, "done") }
            runCatching { http.dispatcher.executorService.shutdown() }
        }
    }
}
