package com.securetalk.feature.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.WifiOff
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.securetalk.core.design.DiagExport
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StIconButton
import com.securetalk.core.design.StScreen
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
     * Pick a channel and make it the talking target before the UI opens it.
     * Choosing a channel used to be implicit (`channels.first()`), so a user with
     * several channels had no way to say which room they wanted to talk in.
     */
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
 * صفحهٔ «اتصال» — تک‌هدفی و بی‌پیچیدگی.
 *
 * طراحی قبلی ۲۲ صفحه ו خانه‌ای با ۵ دکمهٔ هم‌وزن در پایین داشت (که دو تای آن‌ها،
 * «ساخت کانال» و «پیوستن با کد»، هر دو به یک صفحه می‌رفتند!) و کاربر برای یافتن
 * مسیر «اتصال به کانال» مجبور به جستجو بود. این بازطراحی یک اصل ساده را دنبال می‌کند:
 *   - تنها کاری که این صفحه انجام می‌دهد، «انتخاب کانال و شروع صحبت» است.
 *   - فهرست کانال، تمام سطح اصلی است؛ هر ردیف یک دکمهٔ بزرگ «ورود و صحبت» است.
 *   - دو اقدام واضح و جدا «ساخت کانال» و «ورود با کد دعوت» دقیقاً کنار فهرست،
 *     هر کدام به مقصد درست خود.
 *   - یک کارت آشکار «بدون اینترنت / حالت محلی» برای مسیر آفلاین.
 *   - بقیهٔ گزینه‌ها (تنظیمات، امنیت، دستگاه‌ها، گزارش عیب‌یابی) در یک منوی «بیشتر»
 *     در بالا پنهان شده‌اند تا با هدف اصلی رقابت نکنند.
 */
@Composable
fun HomeScreen(
    onOpenChannel: (String, String) -> Unit,
    onCreateChannel: () -> Unit,
    onJoinChannel: () -> Unit,
    onGoLocalNetwork: () -> Unit,
    onGoSettings: () -> Unit,
    onGoDiagnostics: () -> Unit,
    onGoSecurity: () -> Unit,
    onGoDevices: () -> Unit,
    viewModel: HomeViewModel = hiltViewModel(),
) {
    val channels by viewModel.channels.collectAsState()
    val connection by viewModel.connectionState.collectAsState()
    val decision by viewModel.pendingDecision.collectAsState()
    val t = stTokens()
    val context = androidx.compose.ui.platform.LocalContext.current
    var menuOpen by rememberSaveable { mutableStateOf(false) }
    // Kept only to remember the last chosen row across recomposition; the list
    // itself is the entry point so no extra "confirm" step is required.
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }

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
        Column(Modifier.verticalScroll(rememberScrollState())) {
            // ---- slim header: one status + one "more" menu -------------------
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("واکی‌تاکی", style = MaterialTheme.typography.titleLarge)
                    Text("گفت‌وگوی صوتی امن", style = MaterialTheme.typography.labelSmall, color = t.greyText)
                }
                ConnectionBadge(state = connectionLabel, connected = online, degraded = degraded)
                Spacer(Modifier.width(4.dp))
                Box {
                    StIconButton(
                        icon = Icons.Filled.MoreVert,
                        contentDescription = "گزینه‌های بیشتر",
                        onClick = { menuOpen = true },
                    )
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("تنظیمات") },
                            onClick = { menuOpen = false; onGoSettings() },
                        )
                        DropdownMenuItem(
                            text = { Text("امنیت و کلیدها") },
                            onClick = { menuOpen = false; onGoSecurity() },
                        )
                        DropdownMenuItem(
                            text = { Text("دستگاه‌ها") },
                            onClick = { menuOpen = false; onGoDevices() },
                        )
                        DropdownMenuItem(
                            text = { Text("گزارش عیب‌یابی") },
                            onClick = { menuOpen = false; onGoDiagnostics() },
                        )
                        DropdownMenuItem(
                            text = { Text("اشتراک خروجی گزارش") },
                            onClick = { menuOpen = false; DiagExport.share(context) },
                        )
                    }
                }
            }

            // ---- reconnect decision (only when actually needed) --------------
            AnimatedVisibility(visible = decision != null, enter = fadeIn() + scaleIn(initialScale = 0.95f)) {
                decision?.let { d ->
                    StCard(
                        Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                        accent = t.amber,
                    ) {
                        Text("اتصال اینترنت قطع شد", style = MaterialTheme.typography.labelLarge, color = t.amber)
                        Text(d.reason, style = MaterialTheme.typography.bodyMedium)
                        Spacer(Modifier.height(10.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StButton("رفتن به حالت محلی", viewModel::confirmSwitchToLocal, compact = true)
                            StButton("ماندن آنلاین", viewModel::stayOnline, compact = true, style = StButtonStyle.Ghost)
                        }
                    }
                }
            }

            // ---- the ONE hero: pick a channel, start talking -----------------
            Spacer(Modifier.height(8.dp))
            Text(
                "برای شروع صحبت، یک کانال انتخاب کنید",
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "روی کانال موردنظر بزنید و مستقیم وارد گفتگو شوید.",
                style = MaterialTheme.typography.bodyMedium,
                color = t.greyText,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(16.dp))

            if (channels.isEmpty()) {
                StCard(Modifier.padding(horizontal = 16.dp), accent = t.emerald) {
                    Text("هنوز کانالی ندارید", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "یک کانال بسازید یا با کد دعوتی که برایتان فرستاده شده وارد شوید.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                    Spacer(Modifier.height(16.dp))
                    PrimaryActionRow(
                        icon = Icons.Filled.Add,
                        label = "ساخت کانال",
                        onClick = onCreateChannel,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Spacer(Modifier.height(10.dp))
                    PrimaryActionRow(
                        icon = Icons.Filled.PersonAdd,
                        label = "ورود با کد دعوت",
                        onClick = onJoinChannel,
                        modifier = Modifier.fillMaxWidth(),
                        accent = t.teal,
                    )
                }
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
                Row(
                    Modifier.padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    StButton(
                        "ساخت کانال",
                        onCreateChannel,
                        Modifier.weight(1f),
                        style = StButtonStyle.Ghost,
                    )
                    StButton(
                        "ورود با کد",
                        onJoinChannel,
                        Modifier.weight(1f),
                        style = StButtonStyle.Ghost,
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // ---- one clear offline entry --------------------------------------
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable(onClick = onGoLocalNetwork)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Filled.WifiOff,
                        contentDescription = null,
                        tint = t.teal,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("بدون اینترنت؟", style = MaterialTheme.typography.labelLarge)
                        Text(
                            "میزبانی یا پیوستن به کانال محلی در همان وای\u200cفای",
                            style = MaterialTheme.typography.labelSmall,
                            color = t.greyText,
                        )
                    }
                    Text("ورود ←", style = MaterialTheme.typography.labelLarge, color = t.teal)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Large, self-explanatory connect row — the whole row is a single tap target. */
@Composable
private fun ChannelConnectRow(
    channel: ChannelInfo,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val t = stTokens()
    val shape = MaterialTheme.shapes.medium
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surface)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StAvatar(channel.name, size = 46.dp)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(channel.name, style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(2.dp))
            Text(
                "${channel.memberCount.faNum()} عضو" +
                    (if (channel.isLocal) " · محلی" else "") +
                    (if (!channel.enabled) " · خاموش" else ""),
                style = MaterialTheme.typography.labelSmall,
                color = if (!channel.enabled) t.txRed else t.greyText,
            )
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(10.dp))
                .background(if (channel.enabled) t.emerald.copy(alpha = 0.16f) else t.txRed.copy(alpha = 0.14f))
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(
                if (channel.enabled) "ورود و صحبت" else "فقط گوش دادن",
                style = MaterialTheme.typography.labelLarge,
                color = if (channel.enabled) t.emerald else t.txRed,
            )
        }
    }
}

/** Big tappable primary action used in the empty state. */
@Composable
private fun PrimaryActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accent: androidx.compose.ui.graphics.Color? = null,
) {
    val t = stTokens()
    val color = accent ?: t.emerald
    val shape = MaterialTheme.shapes.small
    Row(
        modifier
            .heightIn(min = 56.dp)
            .clip(shape)
            .background(color.copy(alpha = 0.14f))
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = color)
        Spacer(Modifier.weight(1f))
        Text("←", style = MaterialTheme.typography.titleMedium, color = color)
    }
}
