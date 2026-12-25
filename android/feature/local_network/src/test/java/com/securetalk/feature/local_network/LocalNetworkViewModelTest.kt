package com.securetalk.feature.local_network

import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.ConnectionTransition
import com.securetalk.core.common.domain.LinkMode
import com.securetalk.core.common.domain.PushToTalkController
import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.EncodedFrame
import com.securetalk.core.common.model.FloorState
import com.securetalk.core.common.model.InvitePayload
import com.securetalk.core.common.model.KeyEnvelope
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.model.MediaPacket
import com.securetalk.core.common.model.Member
import com.securetalk.core.common.model.TransportState
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.database.dao.ChannelDao
import com.securetalk.core.database.dao.MemberDao
import com.securetalk.core.database.entity.ChannelEntity
import com.securetalk.core.database.entity.MemberEntity
import com.securetalk.core.network.impl.LocalChannelManager
import com.securetalk.core.network.localhost.LocalHostServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * T4-2: OfflineHub ViewModel locks
 *  - double-tapping «شروع گروه» must create exactly one local channel;
 *  - hostRunning mirrors the real LocalHostServer state even when the service
 *    was already running before the ViewModel existed or stopped on its own.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class LocalNetworkViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val dao = FakeChannelDao()
    private val serverScope = TestScope(dispatcher)
    private val server = LocalHostServer(serverScope)
    private val manager = LocalChannelManager(
        channelDao = dao,
        memberDao = FakeMemberDao(),
        ownUserId = { "user-1" },
        ownDisplayName = { "میزبان" },
        ownDeviceId = { "device-host" },
    )

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        runCatching { server.stop() }
        Dispatchers.resetMain()
    }

    private fun viewModel(): LocalNetworkViewModel = LocalNetworkViewModel(
        connectionMonitor = FakeConnectionMonitor(),
        localChannels = manager,
        transport = FakeTransport(),
        localHostServer = server,
        ptt = FakePtt(),
        audioEngine = FakeAudioEngine(),
    )

    @Test
    fun double_click_start_group_creates_one_channel() = runTest(dispatcher) {
        val vm = viewModel()
        runCurrent()

        var serviceStarts = 0
        val startService = {
            serviceStarts++
            if (!server.isRunning) server.start(0)
        }

        vm.startQuickGroup(startService)
        assertTrue("startingGroup must lock while the coroutine is pending", vm.startingGroup.value)
        vm.startQuickGroup(startService)
        vm.startQuickGroup(startService)

        advanceUntilIdle()

        assertEquals("foreground service must be started once", 1, serviceStarts)
        assertEquals("only one local channel may be created", 1, dao.created.size)
        assertFalse("startingGroup must release after completion", vm.startingGroup.value)
        assertTrue(vm.hostRunning.value)
        assertEquals(dao.created.first().id, vm.quickHostChannelId.value)
        assertFalse(vm.inviteQr.value.isNullOrBlank())
    }

    @Test
    fun host_running_reflects_server_started_before_viewmodel() = runTest(dispatcher) {
        assertTrue(server.start(0).isSuccess)

        val vm = viewModel()
        advanceUntilIdle()

        assertTrue("must pick up an already-running service", vm.hostRunning.value)

        server.stop()
        advanceUntilIdle()

        assertFalse("must observe the service stopping on its own", vm.hostRunning.value)
    }

    @Test
    fun host_running_tracks_external_start_after_viewmodel() = runTest(dispatcher) {
        val vm = viewModel()
        advanceUntilIdle()
        assertFalse(vm.hostRunning.value)

        assertTrue(server.start(0).isSuccess)
        advanceUntilIdle()
        assertTrue(vm.hostRunning.value)

        server.stop()
        advanceUntilIdle()
        assertFalse(vm.hostRunning.value)
    }

    private class FakeChannelDao : ChannelDao {
        val created = mutableListOf<ChannelEntity>()
        private val state = MutableStateFlow<List<ChannelEntity>>(emptyList())
        override fun observeAll(): Flow<List<ChannelEntity>> = state
        override suspend fun get(id: String): ChannelEntity? = state.value.firstOrNull { it.id == id }
        override suspend fun upsert(channel: ChannelEntity) {
            created += channel
            state.value = state.value.filterNot { it.id == channel.id } + channel
        }
        override suspend fun upsertAll(channels: List<ChannelEntity>) {
            channels.forEach { upsert(it) }
        }
        override suspend fun delete(id: String) {
            state.value = state.value.filterNot { it.id == id }
        }
        override suspend fun updateEpoch(id: String, epoch: Long) = Unit
        override suspend fun updateEnabled(id: String, enabled: Boolean) = Unit
    }

    private class FakeMemberDao : MemberDao {
        override fun observeForChannel(channelId: String): Flow<List<MemberEntity>> = emptyFlow()
        override suspend fun getForChannel(channelId: String): List<MemberEntity> = emptyList()
        override suspend fun upsertAll(members: List<MemberEntity>) = Unit
        override suspend fun delete(channelId: String, userId: String) = Unit
        override suspend fun deleteAllForChannel(channelId: String) = Unit
    }

    private class FakeConnectionMonitor : ConnectionMonitor {
        override val state: StateFlow<ConnectionState> = MutableStateFlow(ConnectionState.ONLINE_CONNECTED)
        override val transitions: Flow<ConnectionTransition> = emptyFlow()
        override val localHosts: StateFlow<List<LocalHostInfo>> = MutableStateFlow(emptyList())
        override val linkMode: StateFlow<LinkMode> = MutableStateFlow(LinkMode.ONLINE)
        override val pendingDecision: StateFlow<ConnectionTransition.RequiresUserDecision?> =
            MutableStateFlow(null)
        override fun dismissPendingDecision() = Unit
        override suspend fun start() = Unit
        override suspend fun stop() = Unit
        override suspend fun confirmSwitchToLocal(host: LocalHostInfo): Result<Unit> = Result.success(Unit)
        override suspend fun confirmSwitchToOnline(): Result<Unit> = Result.success(Unit)
        override suspend fun probeLocalHosts() = Unit
    }

    private class FakeTransport : CommunicationTransport {
        private val flow = MutableSharedFlow<WsEvent>(extraBufferCapacity = 16)
        override val events: SharedFlow<WsEvent> = flow.asSharedFlow()
        override val state: StateFlow<TransportState> = MutableStateFlow(TransportState.DISCONNECTED)
        override suspend fun connect(): Result<Unit> = Result.success(Unit)
        override suspend fun disconnect() = Unit
        override suspend fun send(command: WsCommand): Result<Unit> = Result.success(Unit)
        override suspend fun sendMedia(packet: MediaPacket) = Unit
        override suspend fun sendKeyEnvelope(envelope: KeyEnvelope): Result<Unit> = Result.success(Unit)
        override suspend fun setActiveChannel(channelId: ChannelId?) = Unit
    }

    private class FakePtt : PushToTalkController {
        override val floorState: StateFlow<FloorState> = MutableStateFlow(FloorState.Idle)
        override val transmitting: StateFlow<Boolean> = MutableStateFlow(false)
        override val remoteSpeaker: StateFlow<DeviceId?> = MutableStateFlow(null)
        override suspend fun press(): Result<Unit> = Result.success(Unit)
        override suspend fun release() = Unit
        override fun setActiveChannel(channelId: ChannelId?) = Unit
        override fun cancel() = Unit
    }

    private class FakeAudioEngine : AudioEngine {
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
}
