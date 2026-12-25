package com.securetalk.feature.local_network

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.LinkMode
import com.securetalk.core.common.domain.PushToTalkController
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.network.impl.LocalChannelManager
import com.securetalk.core.network.impl.QrPayload
import com.securetalk.core.network.localhost.LocalHostServer
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.URL
import javax.inject.Inject

/** State of a join attempt as seen by the guest device. */
sealed interface LocalJoinStatus {
    data object Idle : LocalJoinStatus
    data object Connecting : LocalJoinStatus
    data class WaitingApproval(val requestId: String) : LocalJoinStatus
    data object Approved : LocalJoinStatus
    data class Denied(val reason: String) : LocalJoinStatus
    data object Joined : LocalJoinStatus
}

/**
 * One-screen offline hub state machine (T3-4 split out of LocalNetworkScreens).
 *
 * Responsibilities:
 *  - host quick-start (foreground LocalHostService + channel + QR),
 *  - nearby discovery / guest join flow (approval, roster, peer caching),
 *  - clean teardown on «ترک گروه / توقف گروه» (leave WS + local transport + services).
 */
@HiltViewModel
class LocalNetworkViewModel @Inject constructor(
    private val connectionMonitor: ConnectionMonitor,
    private val localChannels: LocalChannelManager,
    private val transport: CommunicationTransport,
    private val localHostServer: LocalHostServer,
    private val ptt: PushToTalkController,
    private val audioEngine: AudioEngine,
) : ViewModel() {

    val hosts: StateFlow<List<LocalHostInfo>> = connectionMonitor.localHosts
    val state = connectionMonitor.state
    val pendingJoins: StateFlow<List<LocalHostServer.PendingJoin>> = localHostServer.pendingJoins

    private val _channels = MutableStateFlow<List<ChannelInfo>>(emptyList())
    val channels: StateFlow<List<ChannelInfo>> = _channels.asStateFlow()

    private val _hostRunning = MutableStateFlow(false)
    val hostRunning: StateFlow<Boolean> = _hostRunning.asStateFlow()

    private val _probing = MutableStateFlow(false)
    /** True while NSD discovery is in flight (spinner next to «بازنگری»). */
    val probing: StateFlow<Boolean> = _probing.asStateFlow()

    private val _hasLanAddress = MutableStateFlow(hasNonLoopbackAddress())
    /** False when the phone is on neither Wi-Fi nor a hotspot (yellow banner). */
    val hasLanAddress: StateFlow<Boolean> = _hasLanAddress.asStateFlow()

    private val _joined = MutableStateFlow<Boolean?>(null)
    val joined: StateFlow<Boolean?> = _joined.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _inviteQr = MutableStateFlow<String?>(null)
    val inviteQr: StateFlow<String?> = _inviteQr.asStateFlow()

    private val _inviteCode = MutableStateFlow<String?>(null)
    val inviteCode: StateFlow<String?> = _inviteCode.asStateFlow()

    private val _selectedHost = MutableStateFlow<LocalHostInfo?>(null)
    val selectedHost: StateFlow<LocalHostInfo?> = _selectedHost.asStateFlow()

    /** Channels this host device entered for voice; the UI shows "در حال صحبت". */
    private val _hostVoiceChannel = MutableStateFlow<String?>(null)
    val hostVoiceChannel: StateFlow<String?> = _hostVoiceChannel.asStateFlow()

    /** Members the host currently allows in each local channel, keyed by channel id. */
    private val _roster = MutableStateFlow<Map<String, List<LocalHostServer.PresentMember>>>(emptyMap())
    val roster: StateFlow<Map<String, List<LocalHostServer.PresentMember>>> = _roster.asStateFlow()

    /** Members the host has cut off, so the UI can offer "restore". */
    private val _revoked = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val revoked: StateFlow<Map<String, List<String>>> = _revoked.asStateFlow()

    private val _hostChannels = MutableStateFlow<List<LocalHostServer.ChannelListing>>(emptyList())
    val hostChannels: StateFlow<List<LocalHostServer.ChannelListing>> = _hostChannels.asStateFlow()

    private val _joinStatus = MutableStateFlow<LocalJoinStatus>(LocalJoinStatus.Idle)
    val joinStatus: StateFlow<LocalJoinStatus> = _joinStatus.asStateFlow()

    /** Exact channel id+name once the local host confirms `joined` — the hub opens THIS channel. */
    private val _lastJoined = MutableStateFlow<Pair<String, String>?>(null)
    val lastJoined: StateFlow<Pair<String, String>?> = _lastJoined.asStateFlow()

    /** Human label for the group/channel we are trying to join, for the waiting card. */
    private val _joiningLabel = MutableStateFlow<String?>(null)
    val joiningLabel: StateFlow<String?> = _joiningLabel.asStateFlow()

    /** Channel the quick-host flow selected on this device. */
    private val _quickHostChannelId = MutableStateFlow<String?>(null)
    val quickHostChannelId: StateFlow<String?> = _quickHostChannelId.asStateFlow()

    private val _startingGroup = MutableStateFlow(false)
    val startingGroup: StateFlow<Boolean> = _startingGroup.asStateFlow()

    init {
        localChannels.channels.onEach { list ->
            val local = list.filter { it.isLocal }
            _channels.value = local
            // Keep the advertised roster in sync so guests can pick from a list.
            localHostServer.setChannels(local.map { LocalHostServer.ChannelListing(it.id.value, it.name) })
        }.launchIn(viewModelScope)

        // The real server can already be running when this ViewModel is created
        // (service outlived the screen) or can stop on its own; mirror its state
        // instead of trusting only local button taps (T4-2).
        localHostServer.running.onEach { up ->
            if (up) {
                _hostRunning.value = true
            } else if (!_startingGroup.value && _hostRunning.value) {
                _hostRunning.value = false
                _inviteQr.value = null
                _hostVoiceChannel.value = null
            }
        }.launchIn(viewModelScope)

        transport.events.onEach { event ->
            when (event) {
                is WsEvent.JoinPending ->
                    _joinStatus.value = LocalJoinStatus.WaitingApproval(event.requestId)
                is WsEvent.JoinApproved -> _joinStatus.value = LocalJoinStatus.Approved
                is WsEvent.JoinDenied -> _joinStatus.value = LocalJoinStatus.Denied(event.reason)
                is WsEvent.Joined -> {
                    _joinStatus.value = LocalJoinStatus.Joined
                    _joined.value = true
                    _lastJoined.value = event.channelId.value to (_joiningLabel.value?.substringBefore(" ·") ?: "گروه آفلاین")
                    // Fetch the approved member list so sender keys have a target list.
                    _selectedHost.value?.let { host ->
                        cacheHostPeers(host, event.channelId.value)
                    }
                }
                else -> Unit
            }
        }.launchIn(viewModelScope)
    }

    fun startHost() {
        _hostRunning.value = true
        _error.value = null
    }

    /**
     * «ترک گروه / توقف گروه» — leave every local group cleanly:
     *  1. send an explicit `leave` WS frame so the server drops our membership/floor,
     *  2. close host channels (guests receive `channel_closed`),
     *  3. stop playback/capture and leave local link mode (disconnecting local transport),
     *  4. stop the foreground LocalHostService (caller) and reset UI state.
     */
    fun stopHost(onStopService: () -> Unit) {
        if (_startingGroup.value) return
        viewModelScope.launch {
            val channelsToLeave = buildSet {
                _hostVoiceChannel.value?.let(::add)
                _quickHostChannelId.value?.let(::add)
                addAll(_channels.value.map { it.id.value })
            }
            channelsToLeave.filter { it.isNotBlank() }.forEach { ch ->
                runCatching { transport.send(WsCommand.Leave(ChannelId(ch))) }
                runCatching { localHostServer.leaveAsHost(ch) }
            }
            runCatching { ptt.release() }
            runCatching { audioEngine.cancelPrewarm() }
            runCatching { audioEngine.stopCapture() }
            runCatching { audioEngine.stopPlayback() }
            runCatching { transport.setActiveChannel(null) }
            // Give host broadcasts (channel_closed) a beat to reach guests before
            // the socket/service is torn down.
            if (channelsToLeave.isNotEmpty()) delay(150)
            if (connectionMonitor.linkMode.value == LinkMode.LOCAL) {
                runCatching { connectionMonitor.confirmSwitchToOnline() }
            } else {
                runCatching { transport.disconnect() }
            }
            runCatching { onStopService() }
            _hostRunning.value = false
            _inviteQr.value = null
            _inviteCode.value = null
            _hostVoiceChannel.value = null
            _quickHostChannelId.value = null
            _roster.value = emptyMap()
            _revoked.value = emptyMap()
            resetJoinFlow()
        }
    }

    /**
     * Host operator picks a local channel for THIS device.
     *
     * The hosting phone is treated as an ordinary member: it joins its own server
     * over loopback, so floor requests, media relay and the roster all see it.
     */
    fun hostJoinChannel(channelId: String, channelName: String, onJoined: () -> Unit) {
        viewModelScope.launch {
            _error.value = null
            val endpoint = localHostServer.loopbackEndpoint()
            if (endpoint == null && !localHostServer.isRunning) {
                _error.value = "ابتدا میزبانی را روشن کنید"
                return@launch
            }
            val loopback = endpoint
                ?: LocalHostInfo(
                    "میزبان محلی",
                    "127.0.0.1",
                    LocalHostServer.NSD_FALLBACK_PORT,
                )
            localHostServer.joinAsHost(channelId)
            _hostVoiceChannel.value = channelId
            transport.setJoinIdentity(localChannels.displayName(), channelName)
            transport.setActiveChannel(ChannelId(channelId))
            connectionMonitor.confirmSwitchToLocal(loopback).onFailure {
                _error.value = it.message ?: "اتصال به میزبان خودتان ناموفق بود"
                return@launch
            }
            refreshRoster(channelId)
            publishPeers(channelId)
            onJoined()
        }
    }

    /** Guest side of [publishPeers]: cache who else is approved in the channel. */
    private fun cacheHostPeers(host: LocalHostInfo, channelId: String) {
        viewModelScope.launch {
            val peers = fetchPeers(host.address, host.port, channelId)
            if (peers.isNotEmpty()) localChannels.cachePeers(channelId, peers)
        }
    }

    private suspend fun fetchPeers(address: String, port: Int, channelId: String): List<DeviceId> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = URL("http://$address:$port/channels/presence?channel_id=$channelId")
                    .openConnection()
                    .apply { connectTimeout = 2_000; readTimeout = 2_000 }
                    .getInputStream().bufferedReader().use { it.readText() }
                JSONArray(body).let { array ->
                    (0 until array.length()).mapNotNull { index ->
                        array.getJSONObject(index).optString("device_id")
                            .takeIf { it.isNotBlank() }
                            ?.let { DeviceId(it) }
                    }
                }
            }.getOrDefault(emptyList())
        }

    /**
     * Fetch the approved member list for [channelId] from this host's own HTTP
     * surface and hand it to the channel manager, so sender keys can be distributed
     * without a prekey directory (offline mode has none).
     */
    fun publishPeers(channelId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val port = localHostServer.boundPort.takeIf { it > 0 } ?: return@launch
            val peers = runCatching {
                val body = URL("http://127.0.0.1:$port/channels/presence?channel_id=$channelId")
                    .openConnection()
                    .apply { connectTimeout = 2_000; readTimeout = 2_000 }
                    .getInputStream().bufferedReader().use { it.readText() }
                JSONArray(body).let { array ->
                    (0 until array.length()).mapNotNull { index ->
                        array.getJSONObject(index).optString("device_id")
                            .takeIf { it.isNotBlank() }
                            ?.let { DeviceId(it) }
                    }
                }
            }.getOrDefault(emptyList())
            localChannels.cachePeers(channelId, peers)
        }
    }

    fun probe() {
        if (_probing.value) return
        _probing.value = true
        viewModelScope.launch {
            _error.value = null
            try {
                connectionMonitor.probeLocalHosts()
            } finally {
                _hasLanAddress.value = hasNonLoopbackAddress()
                _probing.value = false
            }
        }
    }

    private fun hasNonLoopbackAddress(): Boolean = localHostServer.localEndpoint() != null

    /** A channel created here belongs to the local host, not the internet backend. */
    fun createLocalChannel(name: String) {
        viewModelScope.launch {
            _error.value = null
            localChannels.createChannel(name.trim().ifBlank { "کانال آفلاین" })
                .onFailure { _error.value = it.message ?: "ساخت کانال ناموفق بود" }
        }
    }

    /** Generate an invite QR that carries this host's LAN address and port. */
    fun createQrInvite(channelId: String) {
        viewModelScope.launch {
            _error.value = null
            localHostServer.setChannels(_channels.value.map {
                LocalHostServer.ChannelListing(it.id.value, it.name)
            })
            localChannels.createInvite(ChannelId(channelId))
                .onSuccess {
                    _inviteQr.value = it.qrPayload
                    _inviteCode.value = it.inviteCode
                }
                .onFailure { _error.value = it.message ?: "ساخت کد دعوت ناموفق بود" }
        }
    }

    fun approve(requestId: String) {
        viewModelScope.launch {
            val channelId = pendingJoins.value.firstOrNull { it.requestId == requestId }?.channelId
            localHostServer.approve(requestId)
                .onSuccess {
                    channelId?.let {
                        refreshRoster(it)
                        // The newcomer can only decrypt if it is in the key target list.
                        publishPeers(it)
                    }
                }
                .onFailure { _error.value = it.message ?: "تأیید ناموفق بود" }
        }
    }

    fun deny(requestId: String) {
        viewModelScope.launch {
            localHostServer.deny(requestId)
                .onFailure { _error.value = it.message ?: "رد درخواست ناموفق بود" }
        }
    }

    /** Host cuts an approved member off the channel (media + floor stop immediately). */
    fun revoke(channelId: String, deviceId: String) {
        localHostServer.revoke(channelId, deviceId)
            .onSuccess {
                refreshRoster(channelId)
                publishPeers(channelId)
            }
            .onFailure { _error.value = it.message ?: "قطع اتصال ناموفق بود" }
    }

    /** Host re-admits a member previously cut off. */
    fun restore(channelId: String, deviceId: String) {
        localHostServer.restore(channelId, deviceId)
            .onSuccess { refreshRoster(channelId) }
            .onFailure { _error.value = it.message ?: "بازگردانی ناموفق بود" }
    }

    fun refreshRoster(channelId: String) {
        _roster.value = _roster.value + (channelId to localHostServer.present(channelId))
        _revoked.value = _revoked.value + (channelId to localHostServer.revokedIn(channelId))
    }

    /** Step 1 of the guest flow: remember the chosen host and load its channels. */
    fun selectHost(host: LocalHostInfo) {
        _selectedHost.value = host
        _hostChannels.value = emptyList()
        _error.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val loaded = runCatching {
                val body = URL("http://${host.address}:${host.port}/channels")
                    .openConnection()
                    .apply { connectTimeout = 3_000; readTimeout = 3_000 }
                    .getInputStream().bufferedReader().use { it.readText() }
                JSONArray(body).let { array ->
                    (0 until array.length()).map { index ->
                        val item = array.getJSONObject(index)
                        LocalHostServer.ChannelListing(
                            item.optString("id"),
                            item.optString("name"),
                        )
                    }
                }
            }.getOrElse {
                _error.value = "لیست کانال‌های میزبان در دسترس نیست"
                emptyList()
            }
            _hostChannels.value = loaded
        }
    }

    /** Step 2 of the guest flow: connect and wait for the host operator. */
    fun requestJoin(host: LocalHostInfo, channelId: String, channelName: String, displayName: String) {
        viewModelScope.launch {
            _error.value = null
            _joined.value = null
            _lastJoined.value = null
            _joiningLabel.value = "$channelName · ${host.hostName}"
            _joinStatus.value = LocalJoinStatus.Connecting
            transport.setJoinIdentity(displayName, channelName)
            val payload = QrPayload.encode(
                code = channelId.take(8).uppercase(),
                channelId = channelId,
                channelName = channelName,
                host = host.address,
                port = host.port,
                hostName = host.hostName,
            )
            localChannels.joinChannel(payload)
                .onFailure { _error.value = it.message ?: "ذخیره کانال محلی ناموفق بود" }
            transport.setActiveChannel(ChannelId(channelId))
            connectionMonitor.confirmSwitchToLocal(host)
                .onFailure {
                    _joinStatus.value = LocalJoinStatus.Idle
                    _error.value = it.message ?: "اتصال به میزبان ناموفق بود"
                }
        }
    }

    /** Paste/scan fallback: an offline QR carries the endpoint as well as the channel. */
    fun joinByQrPayload(payload: String) {
        val parsed = QrPayload.parse(payload)
        if (parsed == null) {
            _error.value = "این محتوا دعوت واکی‌تاکی نیست"
            return
        }
        val hostAddress = parsed.host
        val parsedChannelId = parsed.channelId
        if (hostAddress.isNullOrBlank() || parsedChannelId.isNullOrBlank()) {
            viewModelScope.launch {
                localChannels.joinChannel(payload)
                    .onSuccess { _joined.value = true }
                    .onFailure { _error.value = it.message ?: "ورود ناموفق" }
            }
            return
        }
        val host = LocalHostInfo(
            parsed.hostName ?: "میزبان آفلاین",
            hostAddress,
            parsed.port ?: LocalHostServer.NSD_FALLBACK_PORT,
        )
        _selectedHost.value = host
        requestJoin(
            host = host,
            channelId = parsedChannelId,
            channelName = parsed.channelName ?: "کانال محلی",
            displayName = localChannels.displayName(),
        )
    }

    fun consumeLastJoined() {
        _lastJoined.value = null
    }

    fun resetJoinFlow() {
        _joinStatus.value = LocalJoinStatus.Idle
        _joined.value = null
        _lastJoined.value = null
        _joiningLabel.value = null
        _error.value = null
    }

    /**
     * One-tap host flow: start foreground service, ensure a local channel exists,
     * and render its invite QR automatically — zero intermediate steps.
     */
    fun startQuickGroup(onStartService: () -> Unit) {
        if (_startingGroup.value) return
        _startingGroup.value = true
        _error.value = null
        viewModelScope.launch {
            onStartService()
            startHost()
            var waited = 0L
            while (!localHostServer.isRunning && waited < 6_000L) {
                delay(150)
                waited += 150
            }
            if (!localHostServer.isRunning) {
                _error.value = "سرویس محلی روشن نشد؛ دوباره امتحان کنید"
                _hostRunning.value = false
                _startingGroup.value = false
                return@launch
            }
            val target = _channels.value.firstOrNull { it.isLocal }
                ?: localChannels.createChannel("گروه بی‌سیم").getOrNull()
            _startingGroup.value = false
            if (target == null) {
                _error.value = "ساخت کانال آفلاین ناموفق بود"
                return@launch
            }
            _quickHostChannelId.value = target.id.value
            localHostServer.setChannels(_channels.value.filter { it.isLocal }.map {
                LocalHostServer.ChannelListing(it.id.value, it.name)
            }.ifEmpty { listOf(LocalHostServer.ChannelListing(target.id.value, target.name)) })
            renderInviteQr(target.id.value, target.name)
            refreshRoster(target.id.value)
        }
    }

    fun renderInviteQr(channelId: String, channelName: String) {
        _quickHostChannelId.value = channelId
        val ep = localHostServer.localEndpoint()
        val code = channelId.take(8).uppercase()
        _inviteQr.value = QrPayload.encode(
            code = code,
            channelId = channelId,
            channelName = channelName,
            host = ep?.address,
            port = ep?.port ?: localHostServer.boundPort.takeIf { it > 0 } ?: LocalHostServer.NSD_FALLBACK_PORT,
            hostName = ep?.hostName ?: "WakiTaki",
        )
        _inviteCode.value = code
    }

    private suspend fun fetchHostChannelsOnce(host: LocalHostInfo): List<LocalHostServer.ChannelListing> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = URL("http://${host.address}:${host.port}/channels")
                    .openConnection()
                    .apply { connectTimeout = 3_000; readTimeout = 3_000 }
                    .getInputStream().bufferedReader().use { it.readText() }
                JSONArray(body).let { array ->
                    (0 until array.length()).map { index ->
                        val item = array.getJSONObject(index)
                        LocalHostServer.ChannelListing(item.optString("id"), item.optString("name"))
                    }
                }
            }.getOrDefault(emptyList())
        }

    /** One-tap join to a discovered host: picks its channel and requests approval immediately. */
    fun joinHostFirstChannel(host: LocalHostInfo) {
        _selectedHost.value = host
        _error.value = null
        viewModelScope.launch {
            val list = fetchHostChannelsOnce(host).ifEmpty {
                // One short retry: host may still be publishing its channel list.
                delay(800)
                fetchHostChannelsOnce(host)
            }
            _hostChannels.value = list
            val chosen = list.firstOrNull()
            if (chosen == null) {
                _error.value = "میزبان هنوز کانالی نساخته است؛ چند ثانیه بعد دوباره بزنید."
                return@launch
            }
            requestJoin(host, chosen.id, chosen.name, localChannels.displayName())
        }
    }

    fun clearError() {
        _error.value = null
    }

    /** Camera permission refused: keep the paste field usable and say why. */
    fun reportCameraDenied() {
        _error.value = "اجازهٔ دوربین داده نشد؛ می‌توانید محتوای QR را دستی بچسبانید"
    }
}
