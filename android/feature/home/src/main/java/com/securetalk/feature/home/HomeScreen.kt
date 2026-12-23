package com.securetalk.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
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
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StScreen
import com.securetalk.core.design.StSectionLabel
import com.securetalk.core.design.StateBlock
import com.securetalk.core.design.faNum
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
 * خانه — «کانال من».
 *
 * Single-purpose structure (UX audit H-1): a short status header, the channel
 * list as the ONLY primary surface (one tap = connect + enter the talk screen),
 * and secondary actions pinned to the bottom. The old screen competed with a
 * crypto hero card, a fake PTT button that merely navigated, and three equal
 * secondary buttons — nothing told the user where to start.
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

    StScreen {
        // ---- status strip ---------------------------------------------------
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("واکی‌تاکی", style = MaterialTheme.typography.titleLarge)
                Text("گفت‌وگوی گروهی امن", style = MaterialTheme.typography.labelSmall, color = t.greyText)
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
                        StButton("ماندن آنلاین", viewModel::stayOnline, compact = true, style = StButtonStyle.Ghost)
                    }
                }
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
                    StCard(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        accent = if (!channel.enabled) t.txRed else t.greyText,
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
                                    "${channel.memberCount.faNum()} عضو" +
                                        (if (channel.isLocal) " · محلی" else "") +
                                        (if (!channel.enabled) " · خاموش" else ""),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = t.greyText,
                                )
                            }
                            StChip(
                                if (!channel.enabled) "خاموش" else "ورود",
                                accent = if (!channel.enabled) t.txRed else t.teal,
                            )
                        }
                    }
                }
            }
        }

        // ---- secondary actions (never compete with the channel list) -----------
        Spacer(Modifier.weight(1f))
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StButton("ساخت کانال", onGoChannels, Modifier.weight(1f), style = StButtonStyle.Primary)
            StButton("پیوستن با کد", onGoChannels, Modifier.weight(1f), style = StButtonStyle.Ghost)
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StButton("حالت آفلاین", onGoLocalNetwork, Modifier.weight(1f), style = StButtonStyle.Ghost, compact = true)
            StButton("تنظیمات", onGoSettings, Modifier.weight(1f), style = StButtonStyle.Ghost, compact = true)
        }
        val diagContext = androidx.compose.ui.platform.LocalContext.current
        StButton(
            "خروجی گزارش عیب‌یابی",
            { com.securetalk.core.design.DiagExport.share(diagContext) },
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            style = StButtonStyle.Ghost,
            compact = true,
        )
        Spacer(Modifier.height(12.dp))
    }
}
