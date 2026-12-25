package com.securetalk.core.network

import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.PreKeyBundleData
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.common.protocol.WsProtocol
import com.securetalk.core.network.auth.TokenManager
import com.securetalk.core.network.impl.LocalPreKeyBundleDirectory
import com.securetalk.core.network.localhost.LocalHostServer
import com.securetalk.core.network.transport.LocalTransport
import com.securetalk.core.security.engine.BcCryptoEngine
import com.securetalk.core.security.group.ChannelMemberDirectory
import com.securetalk.core.security.group.EnvelopeTransport
import com.securetalk.core.security.group.SenderKeyManager
import com.securetalk.core.security.session.DeviceIdentityManager
import com.securetalk.core.security.session.SecureSessionManagerImpl
import com.securetalk.core.security.store.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * T4-1: end-to-end offline voice pipeline over a REAL [LocalHostServer] and
 * REAL [LocalTransport] sockets, using the REAL BouncyCastle crypto stack:
 *
 *   publish public bundles -> keys.bundle.request/offer -> X3DH pairwise session
 *   -> sender-key envelope relayed over WS -> encryptMedia -> binary WS media relay
 *   -> decryptMedia byte-equal, for 100 sequential frames with increasing seq and
 *   no ReplayWindow rejection.
 *
 * Also covers WS reconnect + rebuilt [LocalPreKeyBundleDirectory] and two sockets
 * sharing one device_id (T1-2 replacement semantics).
 */
class LocalVoicePipelineIntegrationTest {

    private companion object {
        const val A_ID = "aaaaaaaa-1111-4111-8111-111111111111"
        const val B_ID = "bbbbbbbb-2222-4222-8222-222222222222"
        const val HOST_ID = "cccccccc-3333-4333-8333-333333333333"
        const val CHANNEL = "channel-voice-pipeline"
    }

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val engine = BcCryptoEngine()
    private val channel = ChannelId(CHANNEL)
    private lateinit var server: LocalHostServer
    private var port = 0
    private val clients = mutableListOf<Client>()
    private val httpClients = mutableListOf<OkHttpClient>()
    private val rawSockets = mutableListOf<RawWs>()

    @Before
    fun setUp() {
        server = LocalHostServer(scope, ownDeviceId = HOST_ID, ownDisplayName = "میزبان")
        server.setChannels(listOf(LocalHostServer.ChannelListing(CHANNEL, "گروه آزمایشی")))
        port = ServerSocket(0).use { it.localPort }
        val started = server.start(port)
        assertTrue("server failed to start: ${started.exceptionOrNull()}", started.isSuccess)
    }

    @After
    fun tearDown() {
        rawSockets.forEach { runCatching { it.close() } }
        clients.forEach { runCatching { runBlocking { it.transport.disconnect() } } }
        runCatching { server.stop() }
        httpClients.forEach { runCatching { it.dispatcher.executorService.shutdown() } }
        scope.cancel()
    }

    @Test
    fun voice_pipeline_bundle_envelope_encrypt_relay_decrypt_100_frames() = runBlocking {
        withTimeout(45_000) {
            val a = newClient(A_ID, "الف")
            val b = newClient(B_ID, "ب")
            a.connectAndJoin(server)
            b.connectAndJoin(server)

            // 1. Publish public key bundles through the host (public fields only).
            publishBundle(a)
            publishBundle(b)

            // 2. Build the crypto stack on both devices.
            val dirA = LocalPreKeyBundleDirectory(a.transport)
            val dirB = LocalPreKeyBundleDirectory(b.transport)
            // Wait until the host stored B's bundle (publish/request are concurrent).
            val peerBundle = awaitBundle(dirA, DeviceId(B_ID))
            assertEquals(B_ID, peerBundle.deviceId.value)
            assertArrayEquals(b.bundle.signedPrekeyPub, peerBundle.signedPrekeyPub)

            val transportA = RelayEnvelopeTransport(a.transport, A_ID)
            val transportB = RelayEnvelopeTransport(b.transport, B_ID)

            val keysA = SenderKeyManager(
                engine = engine,
                sessionManager = SecureSessionManagerImpl(engine, a.identity, dirA),
                identityManager = a.identity,
                envelopeTransport = transportA,
                memberDirectory = members(listOf(DeviceId(B_ID))),
            )
            val keysB = SenderKeyManager(
                engine = engine,
                sessionManager = SecureSessionManagerImpl(engine, b.identity, dirB),
                identityManager = b.identity,
                envelopeTransport = transportB,
                memberDirectory = members(listOf(DeviceId(A_ID))),
            )

            // 3. B listens for the sender-key envelope BEFORE A distributes it.
            val receivedEnvelope = CompletableDeferred<Result<Unit>>()
            val collector = scope.launch {
                transportB.incoming.filterIsInstance<KeyEnvelope>().collect { envelope ->
                    if (envelope.senderDeviceId == DeviceId(A_ID)) {
                        receivedEnvelope.complete(keysB.handleEnvelopeReceived(envelope))
                    }
                }
            }

            // 4. A ensures its sender key: fetches B's bundle, opens X3DH, sends envelope.
            val ensured = keysA.ensureSenderKey(channel, listOf(DeviceId(B_ID)))
            assertTrue("ensureSenderKey failed: ${ensured.exceptionOrNull()}", ensured.isSuccess)
            val accepted = withTimeout(5_000) { receivedEnvelope.await() }
            assertTrue("B rejected sender-key envelope: ${accepted.exceptionOrNull()}", accepted.isSuccess)
            collector.cancel()

            // 5. A takes the floor so the host relays its binary media frames.
            assertTrue(a.transport.send(WsCommand.FloorRequest(channel)).isSuccess)
            val granted = a.awaitEvent(5_000) {
                it is WsEvent.FloorGranted && it.channelId == channel && it.holder == DeviceId(A_ID)
            }
            assertTrue("A never received floor.granted: $granted", granted != null)
            b.drainMedia()

            // 6. One frame: encryptMedia -> binary WS -> relay -> decryptMedia byte-equal.
            val firstPlain = "سلام واکی‌تاکی".toByteArray(Charsets.UTF_8)
            val firstPacket = keysA.encryptMedia(channel, firstPlain).getOrThrow()
            a.transport.sendMedia(firstPacket)
            val firstReceived = b.awaitMedia(5_000)
            assertNotNull("first media packet never reached B", firstReceived)
            assertEquals(firstPacket, firstReceived)
            val firstDecrypted = keysB.decryptMedia(channel, firstReceived!!)
            assertTrue("first decrypt failed: ${firstDecrypted.exceptionOrNull()}", firstDecrypted.isSuccess)
            assertArrayEquals(firstPlain, firstDecrypted.getOrThrow())

            // 7. 100 sequential frames: strictly increasing seq, all decrypt (no replay reject).
            var previousSeq = firstReceived.sequence
            var previousPlain: ByteArray? = null
            for (i in 0 until 100) {
                val plain = ByteArray(64) { j -> ((i * 31 + j * 7) and 0xFF).toByte() }
                val packet = keysA.encryptMedia(channel, plain).getOrThrow()
                a.transport.sendMedia(packet)
                val received = b.awaitMedia(5_000)
                assertNotNull("frame #$i never reached B", received)
                received!!
                assertEquals(DeviceId(A_ID), received.sender)
                assertTrue(
                    "seq must be strictly increasing: prev=$previousSeq now=${received.sequence} at #$i",
                    received.sequence > previousSeq,
                )
                val decrypted = keysB.decryptMedia(channel, received)
                assertTrue(
                    "frame #$i (seq=${received.sequence}) rejected: ${decrypted.exceptionOrNull()}",
                    decrypted.isSuccess,
                )
                assertArrayEquals(plain, decrypted.getOrThrow())
                assertFalse(
                    "consecutive plaintexts must differ",
                    previousPlain?.contentEquals(plain) ?: false,
                )
                previousSeq = received.sequence
                previousPlain = plain
            }
        }
    }

    @Test
    fun reconnect_and_rebuilt_bundle_directory_still_receives_offer() = runBlocking {
        withTimeout(25_000) {
            val a = newClient(A_ID, "الف")
            val b = newClient(B_ID, "ب")
            a.connectAndJoin(server)
            b.connectAndJoin(server)
            publishBundle(a)
            publishBundle(b)

            // Precondition: B can fetch A's bundle before disconnecting.
            val before = awaitBundle(LocalPreKeyBundleDirectory(b.transport), DeviceId(A_ID))
            assertEquals(A_ID, before.deviceId.value)
            assertArrayEquals(a.bundle.identitySigningPub, before.identitySigningPub)

            // Disconnect B's WS, reconnect, and wait for a fresh approval.
            b.transport.disconnect()
            b.drainEvents()
            assertTrue("reconnect failed", b.transport.connect().isSuccess)
            // onOpen automatically re-sends join for the still-active channel.
            val pending = awaitPending(server, B_ID)
            assertTrue(server.approve(pending.requestId).isSuccess)
            val joined = b.awaitEvent(5_000) {
                it is WsEvent.Joined && it.channelId == channel && it.deviceId == DeviceId(B_ID)
            }
            assertNotNull("B never re-joined after reconnect", joined)

            // Rebuild the offline directory on the new socket; BundleOffer must still work.
            val rebuilt = LocalPreKeyBundleDirectory(b.transport)
            val offered = withTimeout(5_000) { rebuilt.bundleFor(DeviceId(A_ID)).getOrThrow() }
            assertNotNull("BundleOffer lost after reconnect", offered)
            assertEquals(A_ID, offered!!.deviceId.value)
            assertArrayEquals(a.bundle.signedPrekeyPub, offered.signedPrekeyPub)
            assertArrayEquals(a.bundle.prekeySignature, offered.prekeySignature)
        }
    }

    @Test
    fun two_sockets_same_device_id_second_wins_and_keeps_bundle_and_floor() = runBlocking {
        withTimeout(20_000) {
            val aIdentity = DeviceIdentityManager(engine, MemStore(A_ID))
            val bundle = aIdentity.publicBundle()

            val first = RawWs(A_ID)
            rawSockets += first
            first.send(WsProtocol.encode(WsCommand.Join(channel, DeviceId(A_ID), "الف")))
            assertNotNull(first.awaitText(4_000) { it.contains("\"joined\"") })
            first.send(WsProtocol.encode(WsCommand.BundlePublish(DeviceId(A_ID), bundle)))

            // A second socket for the same device_id must replace the first one.
            val second = RawWs(A_ID)
            rawSockets += second
            Thread.sleep(500)
            assertTrue("replacement socket must stay open", second.isOpen())

            second.send(WsProtocol.encode(WsCommand.Join(channel, DeviceId(A_ID), "الف")))
            assertNotNull(second.awaitText(4_000) { it.contains("\"joined\"") })

            // The old socket's finally must NOT have wiped A's published bundle.
            val b = newClient(B_ID, "ب")
            b.connectAndJoin(server)
            val requester = RawWs(B_ID)
            rawSockets += requester
            requester.send(WsProtocol.encode(WsCommand.Join(channel, DeviceId(B_ID), "ب")))
            assertNotNull(requester.awaitText(4_000) { it.contains("\"joined\"") })
            requester.send(WsProtocol.encode(WsCommand.BundleRequest("after-replace", DeviceId(A_ID))))
            val offer = requester.awaitText(4_000) {
                it.contains("\"after-replace\"") && it.contains("\"found\":true")
            }
            assertNotNull("bundle was wiped by the superseded socket", offer)

            // The replacement socket keeps channel membership and can hold the floor.
            second.send(WsProtocol.encode(WsCommand.FloorRequest(channel)))
            val floor = second.awaitText(4_000) {
                it.contains("\"floor.granted\"") || it.contains("\"floor.denied\"")
            }
            assertNotNull("replacement socket got no floor answer", floor)
            assertTrue("replacement socket lost membership: $floor", floor!!.contains("\"floor.granted\""))
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun newClient(id: String, name: String): Client {
        val client = Client(id, name, MemStore(id))
        clients += client
        return client
    }

    private suspend fun publishBundle(client: Client) {
        val sent = client.transport.send(WsCommand.BundlePublish(DeviceId(client.id), client.bundle))
        assertTrue("bundle publish failed: ${sent.exceptionOrNull()}", sent.isSuccess)
    }

    private suspend fun awaitBundle(
        directory: LocalPreKeyBundleDirectory,
        target: DeviceId,
    ): PreKeyBundleData = withTimeout(6_000) {
        var lastError: Throwable? = null
        while (true) {
            val result = directory.bundleFor(target)
            if (result.isSuccess && result.getOrNull() != null) return@withTimeout result.getOrNull()!!
            lastError = result.exceptionOrNull() ?: lastError
            delay(50)
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable: $lastError")
    }

    private suspend fun awaitPending(server: LocalHostServer, deviceId: String): LocalHostServer.PendingJoin =
        withTimeout(6_000) {
            while (true) {
                val found = server.pendingJoins.value.firstOrNull {
                    it.deviceId == deviceId && it.requestId.isNotEmpty()
                }
                if (found != null) return@withTimeout found
                delay(20)
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        }

    private fun members(ids: List<DeviceId>): ChannelMemberDirectory = object : ChannelMemberDirectory {
        override suspend fun memberDevices(channelId: ChannelId): List<DeviceId> = ids
    }

    private class MemStore(deviceId: String? = null) : SecretStore {
        private val map = ConcurrentHashMap<String, ByteArray>()
        init {
            if (deviceId != null) map["device_id"] = deviceId.toByteArray(Charsets.UTF_8)
        }
        override fun storeSecret(name: String, plaintext: ByteArray) { map[name] = plaintext.copyOf() }
        override fun loadSecret(name: String): ByteArray? = map[name]?.copyOf()
        override fun deleteSecret(name: String) { map.remove(name) }
        override fun containsSecret(name: String): Boolean = map.containsKey(name)
    }

    private inner class RelayEnvelopeTransport(
        private val transport: LocalTransport,
        private val ownDeviceId: String,
    ) : EnvelopeTransport {
        override suspend fun distribute(envelopes: List<KeyEnvelope>): Result<Unit> {
            var delivered = 0
            envelopes.forEach { envelope ->
                if (transport.sendKeyEnvelope(envelope).isSuccess) delivered++
            }
            return if (envelopes.isNotEmpty() && delivered == 0) {
                Result.failure(IllegalStateException("No key envelope delivered"))
            } else {
                Result.success(Unit)
            }
        }

        override val incoming: Flow<KeyEnvelope> = transport.events
            .filterIsInstance<WsEvent.KeyEnvelopeReceived>()
            .map { event ->
                KeyEnvelope(
                    channelId = event.channelId,
                    epoch = event.epoch,
                    senderDeviceId = event.senderDeviceId,
                    recipientDeviceId = DeviceId(ownDeviceId),
                    ciphertext = event.envelope,
                )
            }
    }

    private inner class Client(
        val id: String,
        private val displayName: String,
        store: SecretStore,
    ) {
        val identity = DeviceIdentityManager(engine, store)
        val bundle = identity.publicBundle()
        private val http = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        val transport = LocalTransport(
            client = http,
            scope = scope,
            tokens = TokenManager(),
            host = "127.0.0.1",
            port = this@LocalVoicePipelineIntegrationTest.port,
            deviceId = id,
        )
        private val events = Channel<WsEvent>(Channel.UNLIMITED)
        private val media = Channel<MediaPacket>(Channel.UNLIMITED)

        init {
            httpClients += http
            scope.launch {
                transport.events.collect { event ->
                    events.trySend(event)
                    if (event is WsEvent.MediaReceived) media.trySend(event.packet)
                }
            }
        }

        suspend fun connectAndJoin(server: LocalHostServer) {
            transport.setJoinIdentity(displayName, "گروه آزمایشی")
            val connected = transport.connect()
            assertTrue("connect failed: ${connected.exceptionOrNull()}", connected.isSuccess)
            transport.setActiveChannel(channel)
            val pending = awaitPending(server, id)
            val approved = server.approve(pending.requestId)
            assertTrue("approve failed: ${approved.exceptionOrNull()}", approved.isSuccess)
            val joined = awaitEvent(5_000) {
                it is WsEvent.Joined && it.channelId == channel && it.deviceId == DeviceId(id)
            }
            assertNotNull("$id never received joined: pending=$pending", joined)
        }

        suspend fun awaitEvent(timeoutMs: Long, predicate: (WsEvent) -> Boolean): WsEvent? =
            withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val event = events.receive()
                    if (predicate(event)) return@withTimeoutOrNull event
                }
                @Suppress("UNREACHABLE_CODE")
                null
            }

        suspend fun awaitMedia(timeoutMs: Long): MediaPacket? =
            withTimeoutOrNull(timeoutMs) { media.receive() }

        fun drainMedia() {
            while (media.tryReceive().isSuccess) Unit
        }

        fun drainEvents() {
            while (events.tryReceive().isSuccess) Unit
            drainMedia()
        }
    }

    /** Raw WS client for the duplicate-device-id replacement scenario. */
    private inner class RawWs(private val deviceId: String) {
        private val http = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build()
        private val texts = LinkedBlockingQueue<String>()
        private val socket: WebSocket

        init {
            httpClients += http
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
                    override fun onMessage(webSocket: WebSocket, bytes: ByteString) = Unit
                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        opened.countDown()
                    }
                },
            )
            assertTrue("raw WS for $deviceId never opened", opened.await(5, TimeUnit.SECONDS))
        }

        fun send(text: String) {
            assertTrue("could not send text", socket.send(text))
        }

        fun isOpen(): Boolean = socket.send("""{"type":"ping","data":{}}""")

        fun awaitText(timeoutMs: Long, predicate: (String) -> Boolean): String? {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val remaining = deadline - System.currentTimeMillis()
                if (remaining <= 0) return null
                val next = texts.poll(remaining, TimeUnit.MILLISECONDS) ?: return null
                if (predicate(next)) return next
            }
        }

        fun close() {
            runCatching { socket.close(1000, "done") }
        }
    }
}
