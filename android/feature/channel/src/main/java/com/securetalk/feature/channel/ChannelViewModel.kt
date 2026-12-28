package com.securetalk.feature.channel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.common.diag.DiagLog
import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.FloorDeniedException
import com.securetalk.core.common.domain.FloorTimeoutException
import com.securetalk.core.common.domain.GroupKeyManager
import com.securetalk.core.common.domain.ParticipantPresence
import com.securetalk.core.common.domain.PushToTalkController
import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.design.floorReasonFa
import com.securetalk.core.network.localhost.LocalHostServer
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.common.model.DeviceId
import com.securetalk.core.common.model.FloorState
import com.securetalk.core.common.model.Member
import com.securetalk.core.common.protocol.WsCommand
import com.securetalk.core.common.protocol.WsEvent
import com.securetalk.core.network.impl.QrPayload
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChannelViewModel @Inject constructor(
    private val ptt: PushToTalkController,
    private val channelManager: ChannelManager,
    private val presence: ParticipantPresence,
    private val connectionMonitor: ConnectionMonitor,
    private val audioEngine: AudioEngine,
    private val groupKeyManager: GroupKeyManager,
    private val localHostServer: LocalHostServer,
    private val transport: CommunicationTransport,
    @com.securetalk.core.common.di.ApplicationScope
    private val appScope: kotlinx.coroutines.CoroutineScope,
) : ViewModel() {

    val floorState: StateFlow<FloorState> = ptt.floorState
    val transmitting: StateFlow<Boolean> = ptt.transmitting

    /**
     * Someone ELSE holding the floor right now. The server broadcasts grants to
     * every member; showing it keeps half-duplex honest — the far side sees the
     * channel is busy instead of an idle PTT button that silently queues.
     */
    val remoteSpeaker: StateFlow<DeviceId?> = ptt.remoteSpeaker
    val members: StateFlow<List<Member>> = presence.activeChannelMembers
    val connectionState: StateFlow<ConnectionState> = connectionMonitor.state
    val audioRoute: StateFlow<AudioRoute> = audioEngine.route
    val routeOptions: StateFlow<List<AudioRoute>> = audioEngine.routeOptions

    private val _activeChannelId = MutableStateFlow<ChannelId?>(null)
    val activeChannelId: StateFlow<ChannelId?> = _activeChannelId.asStateFlow()

    /**
     * True only for the ViewModel that actually owns the live channel session
     * (the one created by ActiveChannelScreen). Secondary screens that merely
     * display channel metadata (ChannelSettingsScreen) get their OWN ViewModel
     * instance; when that instance is cleared it must NOT touch the shared
     * AudioEngine/transport — doing so stopped playback, sent `leave` and
     * detached the active channel of the real session, leaving one device deaf
     * and mute after visiting «اطلاعات کانال».
     */
    private var ownsSession = false

    /** Real LocalHostServer state: the in-chat QR button appears only while hosting. */
    val hostRunning: StateFlow<Boolean> = localHostServer.running

    private val _forcedExit = MutableStateFlow<String?>(null)
    /** Set when the host revokes us or closes the group; UI shows it and returns to hub. */
    val forcedExit: StateFlow<String?> = _forcedExit.asStateFlow()

    init {
        viewModelScope.launch {
            transport.events.collect { event ->
                when (event) {
                    is WsEvent.MemberRevoked -> {
                        if (event.channelId == _activeChannelId.value) {
                            handleForcedExit("میزبان شما را از گروه خارج کرد")
                        }
                    }
                    is WsEvent.ChannelEvent -> {
                        if (event.channelId == _activeChannelId.value &&
                            event.kind == WsEvent.ChannelEventKind.CHANNEL_CLOSED
                        ) {
                            handleForcedExit("میزبان گروه را بست و شما را از گروه خارج کرد")
                        }
                    }
                    else -> Unit
                }
            }
        }
    }

    private suspend fun handleForcedExit(message: String) {
        val id = _activeChannelId.value ?: return
        DiagLog.i("Channel", "forced exit channel=${id.value}: $message")
        ownsSession = false
        runCatching { ptt.release() }
        runCatching { audioEngine.cancelPrewarm() }
        runCatching { audioEngine.stopCapture() }
        runCatching { audioEngine.stopPlayback() }
        runCatching { transport.setActiveChannel(null) }
        runCatching { presence.setActiveChannel(null) }
        runCatching { channelManager.leaveChannel(id) }
        _activeChannelId.value = null
        _forcedExit.value = message
    }

    fun consumeForcedExit() {
        _forcedExit.value = null
    }

    /** Invite QR for this hosted local channel (same payload format as the hub). */
    fun inviteQrPayload(channelId: String, channelName: String): String {
        val ep = localHostServer.localEndpoint()
        return QrPayload.encode(
            code = channelId.take(8).uppercase(),
            channelId = channelId,
            channelName = channelName,
            host = ep?.address,
            port = ep?.port ?: localHostServer.boundPort.takeIf { it > 0 } ?: LocalHostServer.NSD_FALLBACK_PORT,
            hostName = ep?.hostName ?: "WakiTaki",
        )
    }

    /** Number of currently connected members in [channelId] (host included). */
    fun connectedCount(channelId: String): Int = localHostServer.present(channelId).size

    /**
     * Join requests waiting on THIS phone's local host for the current channel.
     * Shown as a small banner on the PTT screen so a host talking inside a channel
     * can approve guests without leaving the conversation and losing the floor.
     */
    val pendingLocalJoins: StateFlow<List<LocalHostServer.PendingJoin>> =
        kotlinx.coroutines.flow.combine(localHostServer.pendingJoins, _activeChannelId) { list, ch ->
            if (ch == null) emptyList() else list.filter { it.channelId == ch.value }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun approveLocalJoin(requestId: String) {
        viewModelScope.launch {
            val ok = localHostServer.approve(requestId).isSuccess
            DiagLog.i("Host", "in-channel approve request=$requestId ok=$ok")
        }
    }

    /** Live channel metadata (including the owner's PTT gate) from the Room cache. */
    val activeChannel: StateFlow<ChannelInfo?> = _activeChannelId
        .flatMapLatest { id ->
            if (id == null) {
                flowOf<ChannelInfo?>(null)
            } else {
                channelManager.channels.map { list -> list.firstOrNull { it.id == id } }
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val channelEnabled: StateFlow<Boolean> = activeChannel
        .map { it?.enabled ?: true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    /**
     * Metadata-only binding for screens that just READ the channel (settings,
     * invite, members). Does not touch the transport, presence or PTT controller,
     * so the live session keeps running untouched while those screens are open
     * or after they are popped.
     */
    fun bindChannel(channelId: String) {
        _activeChannelId.value = ChannelId(channelId)
    }

    fun openChannel(channelId: String) {
        val id = ChannelId(channelId)
        DiagLog.i("UI", "openChannel $channelId")
        ownsSession = true
        _activeChannelId.value = id
        ptt.setActiveChannel(id)
        viewModelScope.launch {
            transport.setActiveChannel(id)
            presence.setActiveChannel(id)
            channelManager.members(id)
        }
    }

    fun leave() {
        viewModelScope.launch {
            val id = _activeChannelId.value ?: return@launch
            ownsSession = false
            runCatching { ptt.release() }
            runCatching { audioEngine.cancelPrewarm() }
            runCatching { audioEngine.stopCapture() }
            runCatching { audioEngine.stopPlayback() }
            // Explicit leave frame: online the backend drops membership; offline the
            // host drops us from the roster and releases any floor lease (T3-2).
            runCatching { transport.send(WsCommand.Leave(id)) }
            runCatching { transport.setActiveChannel(null) }
            runCatching { presence.setActiveChannel(null) }
            runCatching { channelManager.leaveChannel(id) }
            _activeChannelId.value = null
        }
    }

    /** Owner-only: open/close PTT for the whole channel. */
    fun setChannelEnabled(enabled: Boolean) {
        val id = _activeChannelId.value ?: return
        viewModelScope.launch {
            channelManager.setChannelEnabled(id, enabled)
                .onSuccess { _lastError.value = null }
                .onFailure { _lastError.value = "تغییر وضعیت کانال ناموفق بود: ${it.message}" }
        }
    }

    fun rotateEpoch() {
        viewModelScope.launch {
            val id = _activeChannelId.value ?: return@launch
            // The server/host is authoritative for the epoch: rotate there first,
            // then wipe old sender keys and adopt the returned epoch. Rotating only
            // locally left the backend on the old epoch, which then rejected our
            // media as epoch_mismatch (and never revoked the old key).
            channelManager.rotateEpoch(id)
                .onSuccess { newEpoch ->
                    groupKeyManager.syncEpoch(id, newEpoch)
                    _lastError.value = null
                }
                .onFailure { _lastError.value = "چرخش دورهٔ رمزنگاری ناموفق بود: ${it.message}" }
        }
    }

    /** PTT press: permission must be granted by the UI before calling. */
    fun onPttDown(micGranted: Boolean) {
        if (!micGranted) {
            DiagLog.w("UI", "PTT press BLOCKED: RECORD_AUDIO permission not granted")
            _lastError.value = "دسترسی میکروفون داده نشده است."
            return
        }
        if (connectionMonitor.state.value == ConnectionState.OFFLINE) {
            DiagLog.w("UI", "PTT press BLOCKED: connection state OFFLINE")
            _lastError.value = "اتصال به سرور قطع است؛ شبکه را بررسی کنید."
            return
        }
        if (!channelEnabled.value) {
            DiagLog.w("UI", "PTT press BLOCKED: channel disabled")
            _lastError.value = "کانال خاموش است؛ تا زمانی که سازنده آن را روشن کند، صحبت ممکن نیست."
            return
        }
        DiagLog.i("UI", "PTT press (mic granted, connection=${connectionMonitor.state.value})")
        viewModelScope.launch {
            ptt.press().onFailure { error ->
                DiagLog.e("UI", "PTT press FAILED", error)
                _lastError.value = when (error) {
                    is FloorDeniedException -> floorReasonFa(error.reason)
                    is FloorTimeoutException -> "پاسخی از سرور نیامد؛ دوباره تلاش کنید."
                    else -> when {
                        error.message?.contains("Transport", ignoreCase = true) == true ->
                            "اتصال صوتی برقرار نشد؛ چند لحظه بعد دوباره تلاش کنید."
                        error.message?.contains("No active channel", ignoreCase = true) == true ->
                            "کانال فعالی انتخاب نشده است."
                        else -> error.message ?: "خطای نامشخص در شروع ارسال"
                    }
                }
            }
        }
    }

    fun onPttUp() {
        viewModelScope.launch { ptt.release() }
    }

    fun setRoute(route: AudioRoute) {
        viewModelScope.launch { audioEngine.setRoute(route) }
    }

    /** One-tap audio route switch: SPEAKER <-> EARPIECE (or BLUETOOTH when attached). */
    fun cycleAudioRoute() {
        val opts = routeOptions.value
        val cur = audioRoute.value
        val preferred = when (cur) {
            AudioRoute.SPEAKER -> if (AudioRoute.BLUETOOTH in opts) AudioRoute.BLUETOOTH else AudioRoute.EARPIECE
            AudioRoute.EARPIECE -> AudioRoute.SPEAKER
            else -> AudioRoute.SPEAKER
        }
        val next = if (preferred in opts) preferred else opts.firstOrNull() ?: preferred
        setRoute(next)
    }

    fun clearError() {
        _lastError.value = null
    }

    override fun onCleared() {
        // Only the ViewModel that actually opened the live session may tear it
        // down. A metadata-only screen (ChannelSettingsScreen) has its own
        // instance with ownsSession == false: stopping the shared AudioEngine,
        // sending `leave` and clearing the active channel from there killed the
        // real conversation (one device went permanently deaf/mute after the
        // user visited «اطلاعات کانال»).
        if (ownsSession) {
            ownsSession = false
            // Release audio + floor on the shared application scope (not a bare
            // orphan scope, and viewModelScope is already cancelled here).
            appScope.launch {
                runCatching { ptt.release() }
                runCatching { audioEngine.cancelPrewarm() }
                runCatching { audioEngine.stopCapture() }
                runCatching { audioEngine.stopPlayback() }
                _activeChannelId.value?.let { id ->
                    runCatching { transport.send(WsCommand.Leave(id)) }
                    runCatching { transport.setActiveChannel(null) }
                }
                runCatching { presence.setActiveChannel(null) }
            }
        }
        super.onCleared()
    }
}
