package com.securetalk.core.common.domain

import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.EncodedFrame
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * T4-2: PTT state-machine edges that previously leaked audio or floor state:
 *  - releasing while queued must ignore a later grant (no startCapture);
 *  - queued -> granted starts capture exactly once;
 *  - leaving the channel mid-talk sends floor.release for the OLD channel and
 *    closes capture.
 */
class PushToTalkStateMachineTest {

    private val channelA = ChannelId("chan-a")
    private val channelB = ChannelId("chan-b")
    private val own = DeviceId("dev-own-00000000")

    private fun controller(
        transport: ScriptedTransport,
        audio: SpyAudioEngine,
        scope: kotlinx.coroutines.CoroutineScope,
    ) = DefaultPushToTalkController(
        transport = transport,
        audioEngine = audio,
        groupKeyManager = NoopGroupKeys(),
        ownDeviceId = own,
        scope = scope,
    )

    @Test
    fun queued_release_before_grant_does_not_start_capture() = runTest {
        val transport = ScriptedTransport(own, initialDenial = 1)
        val audio = SpyAudioEngine()
        val controller = controller(transport, audio, this)
        controller.setActiveChannel(channelA)

        val result = controller.press()
        assertTrue(result.isSuccess)
        assertTrue(controller.floorState.value is FloorState.Queued)
        assertEquals(1, controller.floorState.value.let { (it as FloorState.Queued).position })

        controller.release()
        transport.emitGrant(channelA)
        runCurrent()

        assertEquals("late grant after release must not start capture", 0, audio.capturesStarted)
        assertFalse(controller.transmitting.value)
        assertTrue(controller.floorState.value is FloorState.Idle)
        controller.cancel()
    }

    @Test
    fun queued_then_granted_starts_capture_exactly_once() = runTest {
        val transport = ScriptedTransport(own, initialDenial = 1)
        val audio = SpyAudioEngine()
        val controller = controller(transport, audio, this)
        controller.setActiveChannel(channelA)

        val result = controller.press()
        assertTrue(result.isSuccess)
        assertEquals(0, audio.capturesStarted)
        assertFalse(controller.transmitting.value)

        transport.emitGrant(channelA)
        runCurrent()

        assertTrue(controller.transmitting.value)
        assertTrue(controller.floorState.value is FloorState.Speaking)
        assertEquals("startCapture must be called exactly once", 1, audio.capturesStarted)
        controller.release()
        assertFalse(controller.transmitting.value)
        assertEquals(1, audio.stops)
        controller.cancel()
    }

    @Test
    fun leaving_channel_mid_talk_sends_release_for_old_channel_and_stops_capture() = runTest {
        val transport = ScriptedTransport(own, initialDenial = null)
        val audio = SpyAudioEngine()
        val controller = controller(transport, audio, this)
        controller.setActiveChannel(channelA)

        val result = controller.press()
        assertTrue(result.isSuccess)
        runCurrent()
        assertTrue(controller.transmitting.value)
        assertEquals(1, audio.capturesStarted)

        controller.setActiveChannel(channelB)
        runCurrent()

        assertTrue(
            "must send floor.release for the old channel",
            transport.sent.any { it is WsCommand.FloorRelease && it.channelId == channelA },
        )
        assertTrue("must not release the newly selected channel", transport.sent.none {
            it is WsCommand.FloorRelease && it.channelId == channelB
        })
        assertEquals("capture must be stopped", 1, audio.stops)
        assertFalse(controller.transmitting.value)
        assertTrue(controller.floorState.value is FloorState.Idle)
        controller.cancel()
    }

    private class SpyAudioEngine : AudioEngine {
        override val captureFrames: Flow<EncodedFrame> = emptyFlow()
        override val route: StateFlow<AudioRoute> = MutableStateFlow(AudioRoute.SPEAKER)
        override val routeOptions: StateFlow<List<AudioRoute>> = MutableStateFlow(listOf(AudioRoute.SPEAKER))

        var capturesStarted = 0
        var stops = 0
        var prewarms = 0
        var prewarmCancels = 0

        override fun prewarmCapture() { prewarms++ }
        override fun cancelPrewarm() { prewarmCancels++ }
        override suspend fun startCapture(): Result<Unit> {
            capturesStarted++
            return Result.success(Unit)
        }
        override suspend fun stopCapture() { stops++ }
        override suspend fun startPlayback(channelId: ChannelId) = Unit
        override suspend fun stopPlayback() = Unit
        override fun submitEncoded(channelId: ChannelId, encodedPayload: ByteArray, plc: Boolean) = Unit
        override suspend fun setRoute(route: AudioRoute) = Unit
        override fun release() = Unit
    }

    private class ScriptedTransport(
        private val own: DeviceId,
        private val initialDenial: Int?,
    ) : CommunicationTransport {
        private val flow = MutableSharedFlow<WsEvent>(replay = 16, extraBufferCapacity = 32)
        override val events: SharedFlow<WsEvent> = flow.asSharedFlow()
        override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.CONNECTED)
        val sent = mutableListOf<WsCommand>()

        suspend fun emitGrant(channel: ChannelId) {
            flow.emit(WsEvent.FloorGranted(channel, own, System.currentTimeMillis() + 60_000))
        }

        override suspend fun connect(): Result<Unit> = Result.success(Unit)
        override suspend fun disconnect() = Unit

        override suspend fun send(command: WsCommand): Result<Unit> {
            sent += command
            if (command is WsCommand.FloorRequest && initialDenial != null) {
                flow.emit(
                    WsEvent.FloorDenied(
                        channelId = command.channelId,
                        reason = "busy",
                        holder = null,
                        queuePosition = initialDenial,
                    ),
                )
            } else if (command is WsCommand.FloorRequest) {
                flow.emit(
                    WsEvent.FloorGranted(
                        channelId = command.channelId,
                        holder = own,
                        leaseExpiresMs = System.currentTimeMillis() + 60_000,
                    ),
                )
            }
            return Result.success(Unit)
        }

        override suspend fun sendMedia(packet: MediaPacket) = Unit
        override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
        override suspend fun setActiveChannel(channelId: ChannelId?) = Unit
    }

    private class NoopGroupKeys : GroupKeyManager {
        override suspend fun ensureSenderKey(channelId: ChannelId, members: List<DeviceId>): Result<Unit> =
            Result.success(Unit)
        override suspend fun rotateEpoch(channelId: ChannelId): Result<Long> = Result.success(1L)
        override suspend fun encryptMedia(channelId: ChannelId, plaintextFrame: ByteArray): Result<MediaPacket> =
            Result.failure(UnsupportedOperationException())
        override suspend fun decryptMedia(channelId: ChannelId, packet: MediaPacket): Result<ByteArray> =
            Result.failure(UnsupportedOperationException())
        override suspend fun handleEnvelopeReceived(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
    }
}
