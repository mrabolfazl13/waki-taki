package com.securetalk.feature.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.Icon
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
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.design.ConnectionBadge
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StIconButton
import com.securetalk.core.design.StScreen
import com.securetalk.core.design.stTokens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val channelManager: ChannelManager,
    val connectionMonitor: ConnectionMonitor,
    private val transport: CommunicationTransport,
) : ViewModel() {

    /** Home's channel list is strictly ONLINE channels; local groups live in the Offline Hub. */
    val channels: StateFlow<List<ChannelInfo>> = channelManager.channels
        .map { list -> list.filterNot { it.isLocal } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val connectionState: StateFlow<ConnectionState> = connectionMonitor.state
    val pendingDecision: StateFlow<ConnectionTransition.RequiresUserDecision?> =
        connectionMonitor.pendingDecision

    init {
        refreshChannels()
        viewModelScope.launch { connectionMonitor.start() }
    }

    fun refreshChannels() {
        viewModelScope.launch { channelManager.refresh() }
    }

    fun selectChannel(id: String, onReady: () -> Unit) {
        viewModelScope.launch {
            transport.setActiveChannel(ChannelId(id))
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
 * خانهٔ ساده‌شده: دو دنیای روشن و جدا از هم — «بی‌سیم آفلاین» و «کانال‌های آنلاین».
 *
 * بدون منوی سه‌نقطه (تنظیمات، امنیت، دستگاه‌ها و گزارش از قبل داخل صفحهٔ تنظیمات هستند)
 * و بدون مخلوط شدن کانال‌های آفلاین در فهرست آنلاین.
 */
@Composable
fun HomeScreen(
    onOpenChannel: (String, String) -> Unit,
    onCreateChannel: () -> Unit,
    onJoinChannel: () -> Unit,
    onGoLocalNetwork: () -> Unit,
    onGoSettings: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val channels by viewModel.channels.collectAsState()
    val connection by viewModel.connectionState.collectAsState()
    val decision by viewModel.pendingDecision.collectAsState()
    val t = stTokens()
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

    // Home stays alive on the back stack while the user is in a channel or invite
    // screen; refresh the roster whenever Home resumes instead of showing stale data.
    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) viewModel.refreshChannels()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val online = connection == ConnectionState.ONLINE_CONNECTED || connection == ConnectionState.LOCAL_AVAILABLE
    val degraded = connection == ConnectionState.DEGRADED || connection == ConnectionState.RECONNECTING
    val connectionLabel = when (connection) {
        ConnectionState.ONLINE_CONNECTED -> "متصل"
        ConnectionState.DEGRADED -> "ضعیف"
        ConnectionState.RECONNECTING -> "در حال اتصال"
        ConnectionState.LOCAL_AVAILABLE -> "محلی"
        ConnectionState.OFFLINE -> "آفلاین"
    }

    StScreen {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
            // Slim header: title + connection badge + ONE settings button.
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("واکی‌تاکی", style = MaterialTheme.typography.titleLarge)
                    Text("بی‌سیم امن، آنلاین یا آفلاین", style = MaterialTheme.typography.labelSmall, color = t.greyText)
                }
                ConnectionBadge(state = connectionLabel, connected = online, degraded = degraded)
                Spacer(Modifier.width(4.dp))
                StIconButton(
                    icon = Icons.Filled.Settings,
                    contentDescription = "تنظیمات",
                    onClick = onGoSettings,
                )
            }

            if (decision != null) {
                StCard(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), accent = t.amber) {
                    Text("اینترنت قطع شد", style = MaterialTheme.typography.labelLarge, color = t.amber)
                    Text("می‌خواهید به بی‌سیم آفلاین بروید؟", style = MaterialTheme.typography.bodyMedium)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        StButton("ورود به آفلاین", onGoLocalNetwork, compact = true)
                        StButton("بعداً", viewModel::stayOnline, compact = true, style = StButtonStyle.Ghost)
                    }
                }
            }

            // ---- HERO 1: Offline walkie-talkie — huge and impossible to miss --------
            StCard(
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                accent = t.teal,
                onClick = onGoLocalNetwork,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Filled.WifiOff, contentDescription = null, tint = t.teal, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("بی‌سیم آفلاین (بدون اینترنت)", style = MaterialTheme.typography.titleLarge)
                        Text("ساخت گروه با QR یا ورود با یک لمس", style = MaterialTheme.typography.bodyMedium, color = t.greyText)
                    }
                    Text("←", style = MaterialTheme.typography.headlineSmall, color = t.teal)
                }
                Spacer(Modifier.height(12.dp))
                StButton("ورود به حالت آفلاین", onGoLocalNetwork, Modifier.fillMaxWidth())
            }

            Spacer(Modifier.height(20.dp))

            // ---- HERO 2: Online channels ------------------------------------------
            Text(
                "کانال‌های آنلاین",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "روی کانال بزنید تا مستقیم وارد گفتگو شوید.",
                style = MaterialTheme.typography.bodySmall,
                color = t.greyText,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(12.dp))

            if (channels.isEmpty()) {
                StCard(Modifier.padding(horizontal = 16.dp)) {
                    Text("کانال آنلاینی ندارید", style = MaterialTheme.typography.titleSmall)
                    Text("بسازید یا با کد دعوت وارد شوید.", style = MaterialTheme.typography.bodySmall, color = t.greyText)
                }
                Spacer(Modifier.height(12.dp))
            } else {
                Column(Modifier.padding(horizontal = 16.dp)) {
                    channels.forEach { channel ->
                        ChannelConnectRow(
                            channel = channel,
                            selected = selectedId == channel.id.value,
                            onClick = {
                                viewModel.selectChannel(channel.id.value) {
                                    selectedId = channel.id.value
                                    onOpenChannel(channel.id.value, channel.name)
                                }
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                }
            }

            Row(
                Modifier.padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StButton("ساخت کانال", onCreateChannel, Modifier.weight(1f), style = StButtonStyle.Ghost)
                StButton("ورود با کد دعوت", onJoinChannel, Modifier.weight(1f), style = StButtonStyle.Ghost)
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun ChannelConnectRow(
    channel: ChannelInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val t = stTokens()
    StCard(Modifier.fillMaxWidth(), accent = t.emerald, onClick = onClick) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            StAvatar(channel.name, speaking = false, size = 44.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(channel.name, style = MaterialTheme.typography.titleMedium)
                Text("${channel.memberCount} عضو", style = MaterialTheme.typography.labelSmall, color = t.greyText)
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(t.emerald.copy(alpha = 0.14f))
                    .padding(horizontal = 14.dp, vertical = 8.dp),
            ) {
                Text("ورود و صحبت", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            }
        }
    }
}
