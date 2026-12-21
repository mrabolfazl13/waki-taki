package com.securetalk.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.ConnectionTransition
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.design.ConnectionBadge
import com.securetalk.core.design.PttButton
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StColors
import com.securetalk.core.design.StSectionLabel
import com.securetalk.core.design.StateBlock
import com.securetalk.core.design.stTokens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val channelManager: ChannelManager,
    val connectionMonitor: ConnectionMonitor,
    private val transport: CommunicationTransport,
) : ViewModel() {

    val channels: StateFlow<List<ChannelInfo>> = channelManager.channels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val connectionState: StateFlow<ConnectionState> = connectionMonitor.state

    /** §8: pending user decision when internet is lost but local hosts exist. */
    val pendingDecision: StateFlow<ConnectionTransition.RequiresUserDecision?> =
        connectionMonitor.pendingDecision

    init {
        viewModelScope.launch { channelManager.refresh() }
        viewModelScope.launch { connectionMonitor.start() }
    }

    fun refresh() {
        viewModelScope.launch { channelManager.refresh() }
    }

    /**
     * Pick a channel and make it the talking target: the transport is told which
     * channel is active (that is what a `join` refers to) before the UI opens it.
     * Choosing a channel used to be implicit (`channels.first()`), so a user with
     * several channels had no way to say which room they wanted to talk in.
     */
    fun selectChannel(id: String, onReady: () -> Unit) {
        viewModelScope.launch {
            transport.setActiveChannel(com.securetalk.core.common.model.ChannelId(id))
            onReady()
        }
    }

    fun confirmSwitchToLocal() {
        viewModelScope.launch {
            val decision = pendingDecision.value ?: return@launch
            val host = decision.localHosts.firstOrNull() ?: return@launch
            connectionMonitor.confirmSwitchToLocal(host)
        }
    }

    fun stayOnline() {
        connectionMonitor.dismissPendingDecision()
    }
}

/**
 * Command Center — the main screen. Shows network state, encryption status,
 * active channel hero, quick channel access and a primary PTT action that
 * routes into the channel (floor control lives in the channel session).
 */
@Composable
fun HomeScreen(
    onOpenChannel: (String, String) -> Unit,
    onGoChannels: () -> Unit,
    onGoLocalNetwork: () -> Unit,
    onGoSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val channels by viewModel.channels.collectAsState()
    val connection by viewModel.connectionState.collectAsState()
    val decision by viewModel.pendingDecision.collectAsState()
    val t = stTokens()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    val online = connection == ConnectionState.ONLINE_CONNECTED || connection == ConnectionState.LOCAL_AVAILABLE
    val degraded = connection == ConnectionState.DEGRADED || connection == ConnectionState.RECONNECTING
    val connectionLabel = when (connection) {
        ConnectionState.ONLINE_CONNECTED -> "متصل"
        ConnectionState.DEGRADED -> "ضعیف"
        ConnectionState.RECONNECTING -> "در حال اتصال"
        ConnectionState.LOCAL_AVAILABLE -> "حالت محلی"
        ConnectionState.OFFLINE -> "آفلاین"
    }
    // Nothing is active until the user says so: a channel is entered from the list
    // below, which is what makes "select, connect, talk" an explicit three steps.
    val activeChannel = channels.firstOrNull { it.id.value == selectedId }

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        // ---- status strip ---------------------------------------------------
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("مرکز فرماندهی", style = MaterialTheme.typography.labelSmall, color = t.greyText)
                Text("واکی‌تاکی", style = MaterialTheme.typography.titleLarge)
            }
            ConnectionBadge(state = connectionLabel, connected = online, degraded = degraded)
        }

        // ---- reconnect decision ---------------------------------------------
        AnimatedVisibility(visible = decision != null, enter = fadeIn() + scaleIn(initialScale = 0.95f)) {
            decision?.let { d ->
                StCard(
                    Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                    accent = t.amber,
                ) {
                    Text("اتصال قطع شد", style = MaterialTheme.typography.labelLarge, color = t.amber)
                    Text(d.reason, style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StButton("رفتن به حالت محلی", viewModel::confirmSwitchToLocal, compact = true)
                        StButton("ماندن آنلاین", viewModel::stayOnline, compact = true, style = com.securetalk.core.design.StButtonStyle.Ghost)
                    }
                }
            }
        }

        // ---- crypto / link hero ----------------------------------------------
        StCard(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            accent = if (online) t.emerald else t.txRed,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("رمزنگاری سرتاسری فعال", style = MaterialTheme.typography.labelLarge, color = t.emerald)
                    Text(
                        "رمزنگاری گروهی با کلید فرستنده؛ بازپخش‌کننده‌ها فقط بسته‌های رمز و نامفهوم می‌بینند",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                }
                StChip(if (online) "اتصال امن" else "بدون اتصال", accent = if (online) t.emerald else t.txRed)
            }
        }

        // ---- active channel / PTT hero ---------------------------------------
        if (activeChannel != null) {
            // PTT only makes sense inside the channel the user entered.
            val selected = activeChannel
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(selected.name, style = MaterialTheme.typography.headlineMedium)
                Spacer(Modifier.height(4.dp))
                StChip(
                    "${selected.memberCount} عضو · دوره ${selected.epoch}" +
                        (if (selected.isLocal) " · محلی" else "") +
                        (if (!selected.enabled) " · خاموش" else ""),
                )
                Spacer(Modifier.height(14.dp))
                PttButton(
                    isSpeaking = false,
                    isQueueing = false,
                    queuePosition = null,
                    connecting = false,
                    error = false,
                    enabled = selected.enabled,
                    onPttDown = { onOpenChannel(selected.id.value, selected.name) },
                    onPttUp = { },
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (selected.enabled) "برای گرفتن کف صحبت، کانال را باز کنید"
                    else "سازنده کانال آن را روشن نکرده است؛ فعلاً فقط می‌توانید گوش دهید.",
                    style = MaterialTheme.typography.labelSmall,
                    color = t.greyText,
                )
            }
        }

        // ---- channel list: pick one, connect, talk ----------------------------
        StSectionLabel(if (channels.isEmpty()) "کانال‌ها" else "کانال‌های شما")
        if (channels.isEmpty()) {
            StateBlock(
                title = "هنوز کانالی ندارید",
                detail = "یک کانال بسازید یا با کد دعوت وارد شوید تا صحبت را شروع کنید.",
                actionLabel = "ساخت یا ورود به کانال",
                onAction = onGoChannels,
            )
        } else {
            Column(Modifier.padding(horizontal = 16.dp)) {
                channels.forEach { channel ->
                    val isSelected = channel.id.value == selectedId
                    StCard(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        accent = when {
                            isSelected -> t.emerald
                            !channel.enabled -> t.txRed
                            else -> t.greyText
                        },
                        onClick = {
                            // One tap = connect to that channel, then open the talk
                            // screen. The channel list is the entry point, so the user
                            // never has to guess which channel they are transmitting to.
                            viewModel.selectChannel(channel.id.value) {
                                selectedId = channel.id.value
                                onOpenChannel(channel.id.value, channel.name)
                            }
                        },
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StAvatar(channel.name, size = 42.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(channel.name, style = MaterialTheme.typography.titleMedium)
                                Text(
                                    "${channel.memberCount} عضو · دوره ${channel.epoch}" +
                                        (if (channel.isLocal) " · محلی" else "") +
                                        (if (!channel.enabled) " · خاموش" else ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = t.greyText,
                                )
                            }
                            StChip(
                                when {
                                    isSelected -> "متصل"
                                    !channel.enabled -> "خاموش"
                                    else -> "انتخاب"
                                },
                                accent = when {
                                    isSelected -> t.emerald
                                    !channel.enabled -> t.txRed
                                    else -> t.teal
                                },
                            )
                        }
                    }
                }
                if (selectedId == null) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "روی یک کانال بزنید تا به آن متصل شوید و صفحهٔ صحبت باز شود.",
                        style = MaterialTheme.typography.labelSmall,
                        color = t.greyText,
                    )
                }
            }
        }

        // ---- bottom actions ------------------------------------------------------
        Spacer(Modifier.height(14.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StButton("کانال‌ها", onGoChannels, Modifier.weight(1f), style = com.securetalk.core.design.StButtonStyle.Ghost, compact = true)
            StButton("آفلاین", onGoLocalNetwork, Modifier.weight(1f), style = com.securetalk.core.design.StButtonStyle.Ghost, compact = true)
            StButton("تنظیمات", onGoSettings, Modifier.weight(1f), style = com.securetalk.core.design.StButtonStyle.Ghost, compact = true)
        }
        Spacer(Modifier.height(24.dp))
    }
}
