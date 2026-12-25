package com.securetalk.core.common.domain

import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.EncodedFrame
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.FloorState
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.TransportState
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the "Transport unavailable" failure: a stale/closed
 * WebSocket used to turn a recoverable condition into a hard PTT failure.
 * The controller must re-open the transport once and retry the floor request.
 */
class PushToTalkRecoveryTest {

    private val channel = ChannelId("chan-1")
    private val own = DeviceId("dev-own-00000000")

    @Test
    fun press_recovers_from_a_stale_socket() = runTest {
        val transport = FakeTransport(channel, own, failFirstFloorRequest = true)
        val controller = DefaultPushToTalkController(
            transport = transport,
            audioEngine = FakeAudioEngine(),
            groupKeyManager = FakeGroupKeys(),
            ownDeviceId = own,
            scope = this,
        )
        controller.setActiveChannel(channel)

        val result = controller.press()

        assertTrue("press must succeed after reconnecting", result.isSuccess)
        assertEquals("transport must be re-opened once", 1, transport.connects)
        assertEquals("stale socket must be dropped first", 1, transport.disconnects)
        assertEquals("floor request is retried exactly once", 2, transport.floorRequests)
        assertTrue(controller.transmitting.value)
    }

    @Test
    fun press_fails_cleanly_when_the_transport_cannot_be_recovered() = runTest {
        val transport = FakeTransport(channel, own, failFirstFloorRequest = true, connectSucceeds = false)
        val controller = DefaultPushToTalkController(
            transport = transport,
            audioEngine = FakeAudioEngine(),
            groupKeyManager = FakeGroupKeys(),
            ownDeviceId = own,
            scope = this,
        )
        controller.setActiveChannel(channel)

        val result = controller.press()

        assertTrue(result.isFailure)
        assertEquals("Transport unavailable", result.exceptionOrNull()?.message)
        assertTrue(controller.floorState.value is FloorState.Denied)
    }

    @Test
    fun press_queued_then_granted_starts_transmitting_without_error() = runTest {
        val transport = QueueFakeTransport(channel, own)
        val controller = DefaultPushToTalkController(
            transport = transport,
            audioEngine = FakeAudioEngine(),
            groupKeyManager = FakeGroupKeys(),
            ownDeviceId = own,
            scope = this,
        )
        controller.setActiveChannel(channel)

        val result = controller.press()

        assertTrue("being queued is not an error", result.isSuccess)
        assertTrue(controller.floorState.value is FloorState.Queued)
        assertTrue("must not transmit until our turn", !controller.transmitting.value)

        transport.emitGrant()
        runCurrent()

        assertTrue("queued speaker starts when granted", controller.transmitting.value)
        assertTrue(controller.floorState.value is FloorState.Speaking)
        controller.release()
        assertTrue(!controller.transmitting.value)
    }

    @Test
    fun press_denied_with_minus_one_queue_position_is_denied_not_queued() = runTest {
        val transport = DenyFakeTransport(channel, own, queuePosition = -1, reason = "not_approved")
        val controller = DefaultPushToTalkController(
            transport = transport,
            audioEngine = FakeAudioEngine(),
            groupKeyManager = FakeGroupKeys(),
            ownDeviceId = own,
            scope = this,
        )
        controller.setActiveChannel(channel)

        val result = controller.press()
        runCurrent()

        assertTrue("hard denial with queue=-1 must fail, not queue", result.isFailure)
        assertTrue(result.exceptionOrNull() is FloorDeniedException)
        assertTrue("must be Denied, not Queued", controller.floorState.value is FloorState.Denied)
        assertTrue(!controller.transmitting.value)
        controller.release()
    }

    @Test
    fun prewarm_starts_on_press_and_cancels_when_denied() = runTest {
        val transport = DenyFakeTransport(channel, own, queuePosition = null, reason = "revoked")
        val audio = PrewarmSpyAudioEngine()
        val controller = DefaultPushToTalkController(
            transport = transport,
            audioEngine = audio,
            groupKeyManager = FakeGroupKeys(),
            ownDeviceId = own,
            scope = this,
        )
        controller.setActiveChannel(channel)
        val result = controller.press()
        runCurrent()

        assertTrue(result.isFailure)
        assertEquals(1, audio.prewarms)
        assertEquals(1, audio.cancelPrewarms)
        assertEquals(0, audio.capturesStarted)
    }

    private class PrewarmSpyAudioEngine : FakeAudioEngine() {
        var prewarms = 0
        var cancelPrewarms = 0
        var capturesStarted = 0
        override fun prewarmCapture() { prewarms++ }
        override fun cancelPrewarm() { cancelPrewarms++ }
        override suspend fun startCapture(): Result<Unit> { capturesStarted++; return Result.success(Unit) }
    }

    private class DenyFakeTransport(
        private val channel: ChannelId,
        private val own: DeviceId,
        private val queuePosition: Int?,
        private val reason: String,
    ) : CommunicationTransport {
        private val flow = MutableSharedFlow<WsEvent>(replay = 8, extraBufferCapacity = 32)
        override val events: SharedFlow<WsEvent> = flow.asSharedFlow()
        override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.CONNECTED)

        override suspend fun connect(): Result<Unit> = Result.success(Unit)
        override suspend fun disconnect() = Unit

        override suspend fun send(command: WsCommand): Result<Unit> {
            if (command is WsCommand.FloorRequest) {
                flow.emit(WsEvent.FloorDenied(channel, reason, null, queuePosition))
            }
            return Result.success(Unit)
        }

        override suspend fun sendMedia(packet: MediaPacket) = Unit
        override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
        override suspend fun setActiveChannel(channelId: ChannelId?) = Unit
    }

    private class QueueFakeTransport(
        private val channel: ChannelId,
        private val own: DeviceId,
    ) : CommunicationTransport {
        private val flow = MutableSharedFlow<WsEvent>(replay = 8, extraBufferCapacity = 32)
        override val events: SharedFlow<WsEvent> = flow.asSharedFlow()
        override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.CONNECTED)

        suspend fun emitGrant() = flow.emit(WsEvent.FloorGranted(channel, own, System.currentTimeMillis() + 60_000))

        override suspend fun connect(): Result<Unit> = Result.success(Unit)
        override suspend fun disconnect() = Unit

        override suspend fun send(command: WsCommand): Result<Unit> {
            if (command is WsCommand.FloorRequest) {
                flow.emit(WsEvent.FloorDenied(channel, "queued", null, 1))
            }
            return Result.success(Unit)
        }

        override suspend fun sendMedia(packet: MediaPacket) = Unit
        override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
        override suspend fun setActiveChannel(channelId: ChannelId?) = Unit
    }

    private class FakeTransport(
        private val channel: ChannelId,
        private val own: DeviceId,
        private val failFirstFloorRequest: Boolean,
        private val connectSucceeds: Boolean = true,
    ) : CommunicationTransport {

        private val flow = MutableSharedFlow<WsEvent>(replay = 8, extraBufferCapacity = 32)
        override val events: SharedFlow<WsEvent> = flow.asSharedFlow()
        override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.CONNECTED)

        var connects = 0
        var disconnects = 0
        var floorRequests = 0
        private var firstRequestSeen = false

        override suspend fun connect(): Result<Unit> {
            connects++
            if (!connectSucceeds) return Result.failure(IllegalStateException("handshake failed"))
            // The server re-acknowledges the join on the new socket (§6).
            flow.emit(WsEvent.Joined(channel, own, 1L))
            return Result.success(Unit)
        }

        override suspend fun disconnect() {
            disconnects++
        }

        override suspend fun send(command: WsCommand): Result<Unit> {
            if (command is WsCommand.FloorRequest) {
                floorRequests++
                if (failFirstFloorRequest && !firstRequestSeen) {
                    firstRequestSeen = true
                    return Result.failure(IllegalStateException("Send failed"))
                }
                flow.emit(WsEvent.FloorGranted(channel, own, System.currentTimeMillis() + 60_000))
            }
            return Result.success(Unit)
        }

        override suspend fun sendMedia(packet: MediaPacket) = Unit

        override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)

        override suspend fun setActiveChannel(channelId: ChannelId?) = Unit
    }

    private open class FakeAudioEngine : AudioEngine {
        override val captureFrames: Flow<EncodedFrame> = emptyFlow()
        override val route: StateFlow<AudioRoute> = MutableStateFlow(AudioRoute.SPEAKER)
        override val routeOptions: StateFlow<List<AudioRoute>> = MutableStateFlow(listOf(AudioRoute.SPEAKER))

        override suspend fun startCapture(): Result<Unit> = Result.success(Unit)
        override suspend fun stopCapture() = Unit
        override suspend fun startPlayback(channelId: ChannelId) = Unit
        override suspend fun stopPlayback() = Unit
        override fun submitEncoded(channelId: ChannelId, encodedPayload: ByteArray, plc: Boolean) = Unit
        override suspend fun setRoute(route: AudioRoute) = Unit
        override fun release() = Unit
    }

    private class FakeGroupKeys : GroupKeyManager {
        override suspend fun ensureSenderKey(channelId: ChannelId, members: List<DeviceId>): Result<Unit> =
            Result.success(Unit)

        override suspend fun rotateEpoch(channelId: ChannelId): Result<Long> = Result.success(1L)

        override suspend fun encryptMedia(channelId: ChannelId, plaintextFrame: ByteArray): Result<MediaPacket> =
            Result.failure(UnsupportedOperationException("no audio in this test"))

        override suspend fun decryptMedia(channelId: ChannelId, packet: MediaPacket): Result<ByteArray> =
            Result.failure(UnsupportedOperationException("no audio in this test"))

        override suspend fun handleEnvelopeReceived(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
    }
}
