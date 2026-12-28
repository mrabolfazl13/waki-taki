package com.securetalk.feature.channel

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.hilt.navigation.compose.hiltViewModel
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.common.model.FloorState
import com.securetalk.core.common.model.PresenceState
import com.securetalk.core.design.ConnectionBadge
import com.securetalk.core.design.PttButton
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.StateBlock
import com.securetalk.core.design.faNum
import com.securetalk.core.design.floorReasonFa
import com.securetalk.core.design.labelFa
import com.securetalk.core.design.OfflineBanner
import com.securetalk.core.design.stTokens
import com.securetalk.core.network.util.QrBitmap
import com.securetalk.core.permissions.RequestPermissions

/**
 * Active Channel — the core experience. Header with live floor status, member
 * strip with presence avatars, audio route chips, and the custom PTT control
 * wired to PushToTalkController. Logic unchanged from the previous screen.
 */
@Composable
fun ActiveChannelScreen(
    channelId: String,
    channelName: String,
    onLeave: () -> Unit = {},
    onOpenSettings: (String) -> Unit = {},
    onStartPttService: () -> Unit = {},
    onStopPttService: () -> Unit = {},
    onKicked: (String) -> Unit = {},
    viewModel: ChannelViewModel = hiltViewModel(),
) {
    val floorState by viewModel.floorState.collectAsState()
    val remoteSpeaker by viewModel.remoteSpeaker.collectAsState()
    val members by viewModel.members.collectAsState()
    val connection by viewModel.connectionState.collectAsState()
    val route by viewModel.audioRoute.collectAsState()
    val routeOptions by viewModel.routeOptions.collectAsState()
    val error by viewModel.lastError.collectAsState()
    val channelEnabled by viewModel.channelEnabled.collectAsState()
    val pendingLocalJoins by viewModel.pendingLocalJoins.collectAsState()
    val hostRunning by viewModel.hostRunning.collectAsState()
    val forcedExit by viewModel.forcedExit.collectAsState()
    val t = stTokens()
    val diagContext = androidx.compose.ui.platform.LocalContext.current
    var menuOpen by remember { mutableStateOf(false) }
    var showHostQr by remember { mutableStateOf(false) }

    // Revoked by the host / group closed: playback+capture already stopped in the
    // ViewModel; show a clear Persian notice and auto-return to the offline hub.
    LaunchedEffect(forcedExit) {
        forcedExit?.let { message ->
            viewModel.consumeForcedExit()
            showHostQr = false
            onKicked(message)
        }
    }

    // Seed from the REAL grant state: starting at `false` and waiting for a
    // callback meant a device that had already granted RECORD_AUDIO still ran the
    // request chain (and could get stuck if a later, unrelated permission such as
    // POST_NOTIFICATIONS was declined) — the PTT stayed disabled and the mic was
    // never opened.
    val micContext = androidx.compose.ui.platform.LocalContext.current
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val rootView = androidx.compose.ui.platform.LocalView.current

    // Keep screen on ONLY while this conversation screen is open.
    DisposableEffect(rootView) {
        rootView.keepScreenOn = true
        onDispose { rootView.keepScreenOn = false }
    }

    // Eyes-free haptic cues: one buzz when our mic opens, two short buzzes on denial.
    val isMineNow = floorState is FloorState.Speaking && (floorState as FloorState.Speaking).isMine
    val deniedNow = floorState is FloorState.Denied
    LaunchedEffect(isMineNow, deniedNow) {
        when {
            isMineNow -> haptic.performHapticFeedback(
                androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
            )
            deniedNow -> {
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                kotlinx.coroutines.delay(140)
                haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
            }
        }
    }
    var micGranted by remember {
        mutableStateOf(
            com.securetalk.core.permissions.hasPermission(
                micContext,
                com.securetalk.core.permissions.StPermissions.RECORD_AUDIO,
            ),
        )
    }

    DisposableEffect(channelId) {
        viewModel.openChannel(channelId)
        onDispose {
            viewModel.onPttUp()
        }
    }

    val isSpeaking = floorState is FloorState.Speaking && (floorState as FloorState.Speaking).isMine
    val isQueueing = floorState is FloorState.Queued
    val queuePosition = (floorState as? FloorState.Queued)?.position
    val connecting = floorState is FloorState.Requesting
    val offline = connection == ConnectionState.OFFLINE
    // Someone else holds the floor and this device is idle: the channel is busy.
    val remoteSpeaking = !isSpeaking && remoteSpeaker != null

    com.securetalk.core.design.StScreen {
        // ---- header -------------------------------------------------------------
        StTopBar(
            title = channelName,
            onBack = {
                viewModel.leave()
                onLeave()
            },
            trailing = {
                ConnectionBadge(
                    state = when (connection) {
                        ConnectionState.ONLINE_CONNECTED -> "خوب"
                        ConnectionState.DEGRADED -> "ضعیف"
                        ConnectionState.RECONNECTING -> "در حال اتصال"
                        ConnectionState.LOCAL_AVAILABLE -> "محلی"
                        ConnectionState.OFFLINE -> "آفلاین"
                    },
                    connected = connection == ConnectionState.ONLINE_CONNECTED || connection == ConnectionState.LOCAL_AVAILABLE,
                    degraded = connection == ConnectionState.DEGRADED || connection == ConnectionState.RECONNECTING,
                )
                if (hostRunning) {
                    // Host can show the invite QR without leaving the conversation (T3-3).
                    TextButton(onClick = { showHostQr = true }) {
                        Text("QR", color = t.emerald)
                    }
                }
                Box {
                    IconButton(onClick = { menuOpen = true }) {
                        Icon(
                            Icons.Filled.MoreVert,
                            contentDescription = "گزینه‌های کانال",
                        )
                    }
                    DropdownMenu(
                        expanded = menuOpen,
                        onDismissRequest = { menuOpen = false },
                    ) {
                        if (routeOptions.size > 1) {
                            routeOptions.forEach { option ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            (if (option == route) "✓ " else "") +
                                                "مسیر صدا: " + option.labelFa(),
                                        )
                                    },
                                    onClick = { menuOpen = false; viewModel.setRoute(option) },
                                )
                            }
                        }
                        DropdownMenuItem(
                            text = { Text("اطلاعات کانال و اعضا") },
                            onClick = { menuOpen = false; onOpenSettings(channelId) },
                        )
                        DropdownMenuItem(
                            text = { Text("چرخش کلیدها") },
                            onClick = { menuOpen = false; viewModel.rotateEpoch() },
                        )
                        DropdownMenuItem(
                            text = { Text("خروجی گزارش عیب‌یابی") },
                            onClick = { menuOpen = false; com.securetalk.core.design.DiagExport.share(diagContext) },
                        )
                        DropdownMenuItem(
                            text = { Text("ترک کانال", color = t.txRed) },
                            onClick = {
                                menuOpen = false
                                viewModel.leave()
                                onLeave()
                            },
                        )
                    }
                }
            },
        )

        OfflineBanner(offline)

        if (!channelEnabled) {
            StCard(
                Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                accent = t.amber,
            ) {
                Text("کانال خاموش است", style = MaterialTheme.typography.labelLarge, color = t.amber)
                Text(
                    "تا زمانی که سازنده کانال آن را روشن کند، فقط می‌توانید گوش دهید.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }

        // ---- floor status hero ----------------------------------------------------
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val holderLabel = when (val fs = floorState) {
                is FloorState.Speaking ->
                    if (fs.isMine) "شما در حال صحبت هستید" else "در حال صحبت · ${holderName(members, fs.holderDeviceId)}"
                is FloorState.Queued -> "در صف صحبت (نوبت ${fs.position.faNum()})"
                is FloorState.Requesting -> "درخواست کف صحبت..."
                is FloorState.Denied -> floorReasonFa(fs.reason)
                FloorState.Idle -> remoteSpeaker
                    ?.let { "در حال صحبت · ${holderName(members, it)} — صبر کنید تا کف آزاد شود" }
                    ?: "کف صحبت آزاد است"
            }
            Text(
                holderLabel,
                style = MaterialTheme.typography.labelLarge,
                color = when {
                    isSpeaking -> t.txRed
                    isQueueing || remoteSpeaking -> t.amber
                    connecting -> t.teal
                    else -> t.greyText
                },
            )
            Spacer(Modifier.height(10.dp))
            val currentHolder = (floorState as? FloorState.Speaking)?.holderDeviceId ?: remoteSpeaker
            StAvatar(
                name = if (isSpeaking) "من" else currentHolder?.let { holderName(members, it) } ?: "—",
                speaking = isSpeaking || remoteSpeaking,
                size = 56.dp,
            )
            if (routeOptions.size > 1) {
                Spacer(Modifier.height(10.dp))
                Row(
                    Modifier
                        .clip(androidx.compose.foundation.shape.RoundedCornerShape(50))
                        .background(t.teal.copy(alpha = 0.13f))
                        .clickable { viewModel.cycleAudioRoute() }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        "مسیر صدا: ${route.labelFa()}",
                        style = MaterialTheme.typography.labelLarge,
                        color = t.teal,
                    )
                    Text("· تغییر", style = MaterialTheme.typography.labelMedium, color = t.greyText)
                }
            }
        }

        // ---- member strip with live presence ---------------------------------------
        LazyRow(
            Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(members, key = { it.deviceId.value }) { member ->
                val speakingNow = (floorState is FloorState.Speaking &&
                    (floorState as FloorState.Speaking).holderDeviceId == member.deviceId) ||
                    remoteSpeaker == member.deviceId
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    StAvatar(member.displayName, speaking = speakingNow, size = 42.dp)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        member.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (speakingNow) t.txRed else t.greyText,
                        maxLines = 1,
                    )
                }
            }
        }

        error?.let {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(it, color = t.txRed, style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = viewModel::clearError) { Text("بی‌خیال") }
            }
        }

        Spacer(Modifier.weight(1f))

        // Host-only: approve incoming guests without leaving the channel.
        if (pendingLocalJoins.isNotEmpty()) {
            PendingLocalJoinsCard(
                pending = pendingLocalJoins,
                onApprove = viewModel::approveLocalJoin,
                onApproveAll = { pendingLocalJoins.forEach { viewModel.approveLocalJoin(it.requestId) } },
            )
        }

        // ---- PTT: requires mic permission; mic-type foreground service starts only
        // AFTER the permission is granted (Android 14 foreground-service rules).
        if (!micGranted) {
            RequestPermissions(
                permissions = listOf(com.securetalk.core.permissions.StPermissions.RECORD_AUDIO),
                onAllGranted = { micGranted = true },
            )
        }
        // Notifications are nice-to-have (foreground-service notice); asking for
        // them separately keeps a decline from gating the microphone.
        com.securetalk.core.permissions.StPermissions.POST_NOTIFICATIONS?.let { post ->
            if (!com.securetalk.core.permissions.hasPermission(micContext, post)) {
                RequestPermissions(permissions = listOf(post), onAllGranted = {})
            }
        }
        androidx.compose.runtime.LaunchedEffect(micGranted) {
            if (micGranted) onStartPttService()
        }
        androidx.compose.runtime.DisposableEffect(Unit) {
            onDispose { onStopPttService() }
        }

        Box(Modifier.padding(vertical = 16.dp), contentAlignment = Alignment.Center) {
            PttButton(
                isSpeaking = isSpeaking,
                isQueueing = isQueueing,
                queuePosition = queuePosition,
                connecting = connecting,
                error = false,
                enabled = micGranted && !offline && channelEnabled,
                onPttDown = { viewModel.onPttDown(micGranted) },
                onPttUp = viewModel::onPttUp,
            )
        }

        // Everything else lives in the single overflow menu in the top bar:
        // channel info, key rotation, audio route, diagnostics, leave. The talk
        // screen now has ONE job — hold to speak — and nothing competes with it.
        Spacer(Modifier.height(8.dp))
    }

    if (showHostQr && hostRunning) {
        Dialog(onDismissRequest = { showHostQr = false }) {
            var connectedCount by remember(channelId) { mutableStateOf(viewModel.connectedCount(channelId)) }
            LaunchedEffect(channelId) {
                while (true) {
                    connectedCount = viewModel.connectedCount(channelId)
                    kotlinx.coroutines.delay(2_000)
                }
            }
            val qrBitmap = remember(channelId, channelName) {
                QrBitmap.generate(viewModel.inviteQrPayload(channelId, channelName), 512)
            }
            StCard(Modifier.fillMaxWidth(), accent = t.emerald) {
                Column(
                    Modifier.fillMaxWidth().padding(12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("دعوت به گروه آفلاین", style = MaterialTheme.typography.titleMedium, color = t.emerald)
                    Text(channelName, style = MaterialTheme.typography.bodyMedium)
                    Image(
                        bitmap = qrBitmap.asImageBitmap(),
                        contentDescription = "کد QR دعوت گروه آفلاین",
                        modifier = Modifier.size(220.dp),
                    )
                    Text(
                        "${connectedCount.faNum()} عضو متصل است",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                    Text(
                        "برای بستن، بیرون کادر را لمس کنید",
                        style = MaterialTheme.typography.labelSmall,
                        color = t.greyText,
                    )
                }
            }
        }
    }
}
private fun holderName(members: List<com.securetalk.core.common.model.Member>, holder: com.securetalk.core.common.model.DeviceId): String =
    members.firstOrNull { it.deviceId == holder }?.displayName ?: holder.value.take(8)

/**
 * In-channel host approval banner (stateless so Compose tests can drive
 * [pending] -> tap «تأیید ورود» -> disappear once approved).
 */
@Composable
fun PendingLocalJoinsCard(
    pending: List<com.securetalk.core.network.localhost.LocalHostServer.PendingJoin>,
    onApprove: (String) -> Unit,
    onApproveAll: () -> Unit,
) {
    val t = stTokens()
    if (pending.isEmpty()) return
    StCard(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        accent = t.amber,
    ) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("درخواست ورود به گروه", style = MaterialTheme.typography.labelLarge, color = t.amber)
            if (pending.size > 1) {
                androidx.compose.material3.TextButton(onClick = onApproveAll) {
                    Text("تأیید همه")
                }
            }
        }
        pending.take(2).forEach { req ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(req.displayName, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f), maxLines = 1)
                StButton("تأیید ورود", { onApprove(req.requestId) }, compact = true)
            }
        }
    }
}

@Composable
fun ChannelSettingsScreen(
    channelId: String,
    onInvite: (String) -> Unit,
    onBack: (() -> Unit)? = null,
    viewModel: ChannelViewModel = hiltViewModel(),
) {
    val members by viewModel.members.collectAsState()
    val activeChannel by viewModel.activeChannel.collectAsState()
    val channelEnabled by viewModel.channelEnabled.collectAsState()
    val t = stTokens()

    // Metadata-only binding: this screen has its own ChannelViewModel instance,
    // and opening/leaving the real session from here (the old openChannel call)
    // meant that popping it sent `leave`, stopped playback and detached the
    // active channel of the live conversation.
    LaunchedEffect(channelId) { viewModel.bindChannel(channelId) }

    // onBack was null: the user could not return from this screen at all and had
    // to kill the app. It now wires to the navigation stack.
    com.securetalk.core.design.StScreen {
        StTopBar(title = "اطلاعات کانال", onBack = onBack)
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            StCard(Modifier.padding(horizontal = 16.dp)) {
                Text("کانال", style = MaterialTheme.typography.labelLarge, color = t.greyText)
                Text(channelId, style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(8.dp))
                Text(
                    "${members.size.faNum()} عضو — حداکثر ۲۰ عضو در هر کانال",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        StButton("دعوت اعضا", { onInvite(channelId) }, Modifier.padding(horizontal = 16.dp))
        if (activeChannel?.isOwner == true) {
            StCard(Modifier.padding(horizontal = 16.dp), accent = if (channelEnabled) t.emerald else t.amber) {
                Text("وضعیت کانال", style = MaterialTheme.typography.labelLarge, color = t.greyText)
                Text(
                    if (channelEnabled) "روشن — اعضا می‌توانند صحبت کنند"
                    else "خاموش — اعضا فقط می‌توانند گوش دهند",
                    style = MaterialTheme.typography.bodyMedium,
                )
                Spacer(Modifier.height(10.dp))
                StButton(
                    if (channelEnabled) "خاموش کردن کانال" else "روشن کردن کانال",
                    { viewModel.setChannelEnabled(!channelEnabled) },
                    Modifier.fillMaxWidth(),
                )
            }
        }
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Text("چرخش کلیدها", style = MaterialTheme.typography.labelLarge, color = t.greyText)
            Text(
                "چرخش کلید، دوره جدیدی از کلید فرستنده می‌سازد: همه فرستنده‌ها کلیدهای خود را " +
                    "به‌صورت جفتی-رمزنگاری‌شده دوباره پخش می‌کنند. تغییر اعضا باید چرخش را فعال کند.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        val diagContext = androidx.compose.ui.platform.LocalContext.current
        StButton(
            "خروجی گزارش عیب‌یابی",
            { com.securetalk.core.design.DiagExport.share(diagContext) },
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            style = StButtonStyle.Ghost,
        )
        Spacer(Modifier.height(8.dp))
        }
    }
}
