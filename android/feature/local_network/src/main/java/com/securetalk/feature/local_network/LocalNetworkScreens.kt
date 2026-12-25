package com.securetalk.feature.local_network

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.LocalHostInfo
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StColors
import com.securetalk.core.design.StSectionLabel
import com.securetalk.core.design.StTextField
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.stTokens
import com.securetalk.core.network.impl.LocalChannelManager
import com.securetalk.core.network.impl.QrPayload
import com.securetalk.core.network.localhost.LocalHostServer
import com.securetalk.core.network.util.QrBitmap
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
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

@HiltViewModel
class LocalNetworkViewModel @Inject constructor(
    private val connectionMonitor: ConnectionMonitor,
    private val localChannels: LocalChannelManager,
    private val transport: CommunicationTransport,
    private val localHostServer: LocalHostServer,
) : ViewModel() {

    val hosts: StateFlow<List<LocalHostInfo>> = connectionMonitor.localHosts
    val state = connectionMonitor.state
    val pendingJoins: StateFlow<List<LocalHostServer.PendingJoin>> = localHostServer.pendingJoins

    private val _channels = MutableStateFlow<List<ChannelInfo>>(emptyList())
    val channels: StateFlow<List<ChannelInfo>> = _channels.asStateFlow()

    private val _hostRunning = MutableStateFlow(false)
    val hostRunning: StateFlow<Boolean> = _hostRunning.asStateFlow()

    private val _joined = MutableStateFlow<Boolean?>(null)
    val joined: StateFlow<Boolean?> = _joined.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _inviteQr = MutableStateFlow<String?>(null)
    val inviteQr: StateFlow<String?> = _inviteQr.asStateFlow()

    private val _inviteCode = MutableStateFlow<String?>(null)
    val inviteCode: StateFlow<String?> = _inviteCode.asStateFlow()

    private val _selectedHost = MutableStateFlow<LocalHostInfo?>(null)

    /** Channels this host device entered for voice; the UI shows "در حال صحبت". */
    private val _hostVoiceChannel = MutableStateFlow<String?>(null)
    val hostVoiceChannel: StateFlow<String?> = _hostVoiceChannel.asStateFlow()
    val selectedHost: StateFlow<LocalHostInfo?> = _selectedHost.asStateFlow()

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

    fun stopHost() {
        _hostRunning.value = false
        _inviteQr.value = null
    }

    /**
     * Host operator picks a local channel for THIS device.
     *
     * The hosting phone is treated as an ordinary member: it joins its own server
     * over loopback, so floor requests, media relay and the roster all see it. Without
     * this the operator could start hosting and see every guest, but pressing PTT sent
     * audio that the server dropped (no join, no floor, no roster entry).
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

    private suspend fun fetchPeers(address: String, port: Int, channelId: String): List<com.securetalk.core.common.model.DeviceId> =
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
                            ?.let { com.securetalk.core.common.model.DeviceId(it) }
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
                            ?.let { com.securetalk.core.common.model.DeviceId(it) }
                    }
                }
            }.getOrDefault(emptyList())
            localChannels.cachePeers(channelId, peers)
        }
    }

    fun probe() {
        viewModelScope.launch {
            _error.value = null
            connectionMonitor.probeLocalHosts()
        }
    }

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
            val endpoint = host.address to host.port
            val channel = channelId
            val payload = QrPayload.encode(
                code = channel.take(8).uppercase(),
                channelId = channelId,
                channelName = channelName,
                host = endpoint.first,
                port = endpoint.second,
                hostName = host.hostName,
            )
            localChannels.joinChannel(payload)
                .onFailure { _error.value = it.message ?: "ذخیره کانال محلی ناموفق بود" }
            transport.setActiveChannel(ChannelId(channelId))
            connectionMonitor.confirmSwitchToLocal(host)
                .onFailure {
                    _joinStatus.value = LocalJoinStatus.Idle
                    _error.value = it.message ?: "اتصال به میزبان ناموفق بود"
                    return@launch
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
                kotlinx.coroutines.delay(150)
                waited += 150
            }
            if (!localHostServer.isRunning) {
                _error.value = "سرویس محلی روشن نشد؛ دوباره امتحان کنید"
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
                kotlinx.coroutines.delay(800)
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

/** Host setup: local service, invite QR, and pending join approvals. */
@Composable
fun HostSetupScreen(
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onGoHotspot: () -> Unit = {},
    onGoJoin: () -> Unit = {},
    /** Opens the channel screen so the host itself can hold the floor and talk. */
    onEnterChannel: (String, String) -> Unit = { _, _ -> },
    viewModel: LocalNetworkViewModel = hiltViewModel(),
) {
    val running by viewModel.hostRunning.collectAsState()
    val channels by viewModel.channels.collectAsState()
    val inviteQr by viewModel.inviteQr.collectAsState()
    val inviteCode by viewModel.inviteCode.collectAsState()
    val pending by viewModel.pendingJoins.collectAsState()
    val roster by viewModel.roster.collectAsState()
    val revoked by viewModel.revoked.collectAsState()
    val error by viewModel.error.collectAsState()
    val voiceChannel by viewModel.hostVoiceChannel.collectAsState()
    var selectedChannel by remember { mutableStateOf<String?>(null) }
    var newChannelName by rememberSaveable { mutableStateOf("") }
    val t = stTokens()

    com.securetalk.core.design.StScreen(modifier = Modifier.verticalScroll(rememberScrollState())) {
        StTopBar(title = "اتصال محلی (آفلاین)")
        Text(
            "یک گوشی میزبان می‌شود و بقیه با QR یا جستجوی خودکار به آن وصل می‌شوند — بدون اینترنت.",
            style = MaterialTheme.typography.bodyMedium,
            color = t.greyText,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        Spacer(Modifier.height(14.dp))
        if (!running) {
            StButton("شروع میزبانی", {
                viewModel.startHost()
                onStartService()
            }, Modifier.padding(horizontal = 16.dp).fillMaxWidth())
        } else {
            StButton("توقف میزبانی", {
                viewModel.stopHost()
                onStopService()
            }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = StButtonStyle.Danger)
        }
        Spacer(Modifier.height(8.dp))
        Row(
            Modifier.padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StButton("راهنمای هات\u200cاسپات", onGoHotspot, Modifier.weight(1f), style = StButtonStyle.Ghost, compact = true)
            StButton("ورود به میزبان", onGoJoin, Modifier.weight(1f), style = StButtonStyle.Ghost, compact = true)
        }

        if (running) {
            Spacer(Modifier.height(16.dp))
            StSectionLabel("دعوت با کد QR")
            StCard(Modifier.padding(horizontal = 16.dp), accent = t.emerald) {
                StTextField(
                    value = newChannelName,
                    onValueChange = { newChannelName = it },
                    label = "نام کانال آفلاین",
                )
                Spacer(Modifier.height(8.dp))
                StButton(
                    "ساخت کانال آفلاین",
                    {
                        viewModel.createLocalChannel(newChannelName)
                        newChannelName = ""
                    },
                    Modifier.fillMaxWidth(),
                    style = StButtonStyle.Ghost,
                )
                Spacer(Modifier.height(10.dp))
                if (channels.isEmpty()) {
                    Text(
                        "کانال آفلاینی موجود نیست — ابتدا یکی بسازید تا دعوتنامه QR بدهید.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                } else {
                    Text("کانال را انتخاب کنید:", style = MaterialTheme.typography.labelLarge, color = t.greyText)
                    Spacer(Modifier.height(6.dp))
                    channels.forEach { channel ->
                        val isSelected = selectedChannel == channel.id.value
                        StCard(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            accent = if (isSelected) t.emerald else t.greyText,
                            onClick = { selectedChannel = channel.id.value },
                        ) {
                            Text(channel.name, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                if (isSelected) "انتخاب شد" else "${channel.memberCount} عضو",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (isSelected) t.emerald else t.greyText,
                            )
                        }
                    }
                    // The operator is a member like everyone else: enter the channel
                    // to get the floor and actually speak (this was missing entirely —
                    // the host could approve guests and then had no way to talk).
                    val chosen = channels.firstOrNull { it.id.value == selectedChannel }
                    val alreadyIn = chosen != null && voiceChannel == chosen.id.value
                    StButton(
                        if (alreadyIn) "بازگشت به کانال و صحبت" else "ورود به کانال و صحبت",
                        {
                            chosen?.let { channel ->
                                viewModel.hostJoinChannel(channel.id.value, channel.name) {
                                    onEnterChannel(channel.id.value, channel.name)
                                }
                            }
                        },
                        Modifier.fillMaxWidth(),
                        enabled = chosen != null,
                    )
                    if (alreadyIn) {
                        Text(
                            "این دستگاه داخل کانال است؛ برای گرفتن کف صحبت دکمهٔ بالا را بزنید.",
                            style = MaterialTheme.typography.labelSmall,
                            color = t.emerald,
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    StButton(
                        "ساخت QR دعوت",
                        { selectedChannel?.let(viewModel::createQrInvite) },
                        Modifier.fillMaxWidth(),
                        style = StButtonStyle.Ghost,
                        enabled = selectedChannel != null,
                    )
                }
                inviteQr?.let { payload ->
                    Spacer(Modifier.height(14.dp))
                    val bitmap: Bitmap = remember(payload) { QrBitmap.generate(payload, 512) }
                    Image(
                        bitmap = bitmap.asImageBitmap(),
                        contentDescription = "کد QR دعوت آفلاین",
                        modifier = Modifier.size(220.dp).align(Alignment.CenterHorizontally),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "کد دعوت: ${inviteCode.orEmpty()}",
                        style = MaterialTheme.typography.titleMedium,
                        color = t.emerald,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    )
                    Text(
                        "این QR شامل آدرس میزبان هم هست؛ طرف مقابل با اسکن یا وارد کردن محتوا، مستقیماً به این میزبان وصل می‌شود.",
                        style = MaterialTheme.typography.bodySmall,
                        color = t.greyText,
                    )
                }
            }

            Spacer(Modifier.height(16.dp))
            StSectionLabel("درخواست‌های ورود")
            StCard(Modifier.padding(horizontal = 16.dp), accent = t.amber) {
                if (pending.isEmpty()) {
                    Text(
                        "هنوز کسی درخواست ورود نداده است. درخواست‌ها پس از اسکن QR یا انتخاب میزبان در لیست ظاهر می‌شوند.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                } else {
                    pending.forEach { request ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Text(
                                "${request.displayName} — ${request.channelName}",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Text(
                                "دستگاه: ${request.deviceId.take(12)}…",
                                style = MaterialTheme.typography.labelSmall,
                                color = t.greyText,
                            )
                            Spacer(Modifier.height(6.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                StButton(
                                    "تأیید",
                                    { viewModel.approve(request.requestId) },
                                    Modifier.weight(1f),
                                    compact = true,
                                )
                                StButton(
                                    "رد",
                                    { viewModel.deny(request.requestId) },
                                    Modifier.weight(1f),
                                    style = StButtonStyle.Danger,
                                    compact = true,
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
            StSectionLabel("اعضای متصل")
            StCard(Modifier.padding(horizontal = 16.dp), accent = t.teal) {
                val channelId = selectedChannel ?: channels.firstOrNull()?.id?.value
                val members = channelId?.let { roster[it] }.orEmpty()
                val cut = channelId?.let { revoked[it] }.orEmpty()
                if (channelId == null) {
                    Text(
                        "اول یک کانال آفلاین بسازید تا اعضا اینجا نمایش داده شوند.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                } else {
                    LaunchedEffect(channelId) { viewModel.refreshRoster(channelId) }
                    if (members.isEmpty()) {
                        Text(
                            "هنوز عضوی متصل نیست. با تأیید درخواست ورود، عضو اینجا اضافه می‌شود.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = t.greyText,
                        )
                    }
                    members.forEach { member ->
                        val isHost = member.host
                        Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    member.displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    modifier = Modifier.weight(1f),
                                )
                                if (isHost) {
                                    Text(
                                        "میزبان",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = t.teal,
                                    )
                                }
                            }
                            Text(
                                "دستگاه: ${member.deviceId.take(12)}…",
                                style = MaterialTheme.typography.labelSmall,
                                color = t.greyText,
                            )
                            if (!isHost) {
                                Spacer(Modifier.height(6.dp))
                                StButton(
                                    "قطع اتصال",
                                    { viewModel.revoke(channelId, member.deviceId) },
                                    Modifier.fillMaxWidth(),
                                    style = StButtonStyle.Danger,
                                    compact = true,
                                )
                            }
                        }
                    }
                    if (cut.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "قطع‌شده‌ها",
                            style = MaterialTheme.typography.titleSmall,
                            color = t.amber,
                        )
                        cut.forEach { deviceId ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    deviceId.take(12) + "…",
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.weight(1f),
                                    color = t.greyText,
                                )
                                StButton(
                                    "بازگردانی",
                                    { viewModel.restore(channelId, deviceId) },
                                    compact = true,
                                )
                            }
                        }
                    }
                }
            }
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = t.txRed, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Guided hotspot setup — never fake hotspot control, open real Android settings. */
@Composable
fun HotspotGuideScreen(
    onBack: () -> Unit = {},
    viewModel: LocalNetworkViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val hosts by viewModel.hosts.collectAsState()
    val t = stTokens()
    com.securetalk.core.design.StScreen(modifier = Modifier.verticalScroll(rememberScrollState())) {
        StTopBar(title = "راه\u200cاندازی هات\u200cاسپات", onBack = onBack)
        StCard(Modifier.padding(horizontal = 16.dp), accent = t.amber) {
            Text(
                "واکی\u200cتاکی نمی\u200cتواند هات\u200cاسپات را خودش روشن کند (اندروید اجازه نمی\u200cدهد). " +
                    "مراحل زیر را انجام دهید و برگردید — بقیه با NSD خودکار میزبان را می\u200cیابند.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(12.dp))
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Text("1.", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Text("تنظیمات اندروید ← شبکه و اینترنت ← هات\u200cاسپات و اشتراک اتصال را باز کنید.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text("2.", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Text("هات\u200cاسپات وای\u200cفای را روشن کنید و نام و رمز آن را یادداشت کنید.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text("3.", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Text("سایر اعضا را به همان هات\u200cاسپات وصل کنید (میزان هم وصل بماند).", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Text("4.", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Text("برگردید و «جستجوی میزبان» را بزنید — دستگاه‌ها ظرف چند ثانیه ظاهر می\u200cشوند.", style = MaterialTheme.typography.bodyMedium)
        }
        Spacer(Modifier.height(14.dp))
        StButton("باز کردن تنظیمات وایرلس", {
            val intent = Intent(Settings.ACTION_WIRELESS_SETTINGS)
            intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK
            runCatching { context.startActivity(intent) }
                .onFailure { context.startActivity(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = StButtonStyle.Ghost)
        LaunchedEffect(Unit) { viewModel.probe() }
        if (hosts.isNotEmpty()) {
            Spacer(Modifier.height(12.dp))
            StCard(Modifier.padding(horizontal = 16.dp), accent = t.teal) {
                Text("میزبان\u200cهای یافت\u200cشده", style = MaterialTheme.typography.labelLarge, color = t.teal)
                hosts.forEach {
                    Text("${it.hostName} — ${it.address}:${it.port}", color = t.teal)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}

/** Guest flow: discover hosts, pick a channel, then wait for host approval. */
@Composable
fun LocalJoinScreen(
    onJoined: () -> Unit,
    initialPayload: String = "",
    viewModel: LocalNetworkViewModel = hiltViewModel(),
) {
    val hosts by viewModel.hosts.collectAsState()
    val selectedHost by viewModel.selectedHost.collectAsState()
    val hostChannels by viewModel.hostChannels.collectAsState()
    val status by viewModel.joinStatus.collectAsState()
    val error by viewModel.error.collectAsState()
    val joined by viewModel.joined.collectAsState()
    var payload by remember { mutableStateOf(initialPayload) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(LocalHostServer.NSD_FALLBACK_PORT.toString()) }
    var guestName by remember { mutableStateOf("") }
    val t = stTokens()

    LaunchedEffect(Unit) { viewModel.probe() }

    // A local deep link already carries host+channel: join straight away instead of
    // making the user scan the same QR a second time.
    LaunchedEffect(initialPayload) {
        if (initialPayload.isNotBlank()) viewModel.joinByQrPayload(initialPayload)
    }

    com.securetalk.core.design.StScreen(modifier = Modifier.verticalScroll(rememberScrollState())) {
        StTopBar(title = "ورود به شبکه آفلاین")
        Spacer(Modifier.height(4.dp))
        StButton("جستجوی میزبان\u200cها (NSD)", viewModel::probe, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = StButtonStyle.Ghost)
        Spacer(Modifier.height(10.dp))

        if (hosts.isEmpty()) {
            Text(
                "میزبانی پیدا نشد. مطمئن شوید هر دو گوشی به یک هات\u200cاسپات/وای\u200cفای متصلاند و سرویس میزبان در گوشی مقابل روشن است.",
                style = MaterialTheme.typography.bodyMedium,
                color = t.greyText,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
        hosts.forEach { host ->
            val isSelected = selectedHost?.address == host.address && selectedHost?.port == host.port
            StCard(
                Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                accent = if (isSelected) t.emerald else t.teal,
                onClick = { viewModel.selectHost(host) },
            ) {
                Text(host.hostName, style = MaterialTheme.typography.titleMedium)
                Text("${host.address}:${host.port}", style = MaterialTheme.typography.labelSmall, color = t.teal)
            }
        }

        selectedHost?.let { host ->
            Spacer(Modifier.height(12.dp))
            StSectionLabel("کانال\u200cهای ${host.hostName}")
            StCard(Modifier.padding(horizontal = 16.dp)) {
                StTextField(
                    value = guestName,
                    onValueChange = { guestName = it },
                    label = "نام شما برای نمایش به میزبان",
                )
                Spacer(Modifier.height(8.dp))
                if (hostChannels.isEmpty()) {
                    Text("دریافت لیست کانال\u200cها…", style = MaterialTheme.typography.bodyMedium, color = t.greyText)
                } else {
                    hostChannels.forEach { channel ->
                        StCard(
                            Modifier.fillMaxWidth().padding(vertical = 3.dp),
                            accent = t.emerald,
                            onClick = {
                                viewModel.requestJoin(
                                    host = host,
                                    channelId = channel.id,
                                    channelName = channel.name,
                                    displayName = guestName.ifBlank { "مهمان" },
                                )
                            },
                        ) {
                            Text(channel.name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        StSectionLabel("ورود با محتوای QR")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            // In-app camera scanner: the user no longer has to run a separate QR app
            // and paste the text here. The scanner returns the full payload, which
            // includes the host address/port so the offline join works with no internet.
            val resultLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
                val text = result.contents
                if (!text.isNullOrBlank()) {
                    payload = text
                    viewModel.joinByQrPayload(text.trim())
                }
            }
            // CAMERA is a runtime permission: launching the capture activity without it
            // shows a black preview instead of a useful error.
            val cameraPermission = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission(),
            ) { granted ->
                if (granted) {
                    resultLauncher.launch(
                        ScanOptions()
                            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                            .setPrompt("کد QR دعوت واکی‌تاکی را داخل کادر بگیرید")
                            .setBeepEnabled(false)
                            .setOrientationLocked(false)
                            .setBarcodeImageEnabled(false),
                    )
                } else {
                    viewModel.reportCameraDenied()
                }
            }
            val context = LocalContext.current
            StButton(
                "اسکن QR با دوربین",
                {
                    val granted = ContextCompat.checkSelfPermission(
                        context,
                        android.Manifest.permission.CAMERA,
                    ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                    if (granted) {
                        resultLauncher.launch(
                            ScanOptions()
                                .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                                .setPrompt("کد QR دعوت واکی‌تاکی را داخل کادر بگیرید")
                                .setBeepEnabled(false)
                                .setOrientationLocked(false)
                                .setBarcodeImageEnabled(false),
                        )
                    } else {
                        cameraPermission.launch(android.Manifest.permission.CAMERA)
                    }
                },
                Modifier.fillMaxWidth(),
                style = StButtonStyle.Ghost,
            )
            Spacer(Modifier.height(10.dp))
            StTextField(
                value = payload,
                onValueChange = { payload = it },
                label = "محتوای کد QR دعوت",
            )
            Spacer(Modifier.height(10.dp))
            StButton(
                "ورود با کد",
                { viewModel.joinByQrPayload(payload.trim()) },
                enabled = payload.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Spacer(Modifier.height(12.dp))
        StSectionLabel("ورود دستی")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StTextField(
                    value = manualHost,
                    onValueChange = { manualHost = it },
                    label = "آی\u200cپی میزبان",
                    modifier = Modifier.weight(2f),
                )
                StTextField(
                    value = manualPort,
                    onValueChange = { manualPort = it },
                    label = "پورت",
                    modifier = Modifier.weight(1f),
                )
            }
            Spacer(Modifier.height(10.dp))
            StButton(
                "جستجوی کانال\u200cهای میزبان",
                {
                    viewModel.selectHost(
                        LocalHostInfo("میزبان دستی", manualHost.trim(), manualPort.toIntOrNull() ?: 53317),
                    )
                },
                enabled = manualHost.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
                style = StButtonStyle.Ghost,
            )
        }

        when (status) {
            is LocalJoinStatus.Connecting -> StatusLine("در حال اتصال به میزبان…", t.teal)
            is LocalJoinStatus.WaitingApproval -> StatusLine("درخواست ورود ارسال شد. منتظر تأیید میزبان…", t.amber)
            is LocalJoinStatus.Approved -> StatusLine("تأیید شد — ورود به کانال…", t.emerald)
            is LocalJoinStatus.Denied -> StatusLine("درخواست رد شد: ${(status as LocalJoinStatus.Denied).reason}", t.txRed)
            is LocalJoinStatus.Joined -> StatusLine("متصل شدید.", t.emerald)
            LocalJoinStatus.Idle -> Unit
        }

        error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = t.txRed, modifier = Modifier.padding(horizontal = 16.dp))
        }
        Spacer(Modifier.height(16.dp))
    }

    LaunchedEffect(joined) {
        if (joined == true) onJoined()
    }
}

@Composable
private fun StatusLine(text: String, color: androidx.compose.ui.graphics.Color) {
    Spacer(Modifier.height(12.dp))
    Text(text, color = color, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 16.dp))
}
