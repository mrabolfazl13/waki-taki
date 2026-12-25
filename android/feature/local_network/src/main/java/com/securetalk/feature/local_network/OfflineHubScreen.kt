package com.securetalk.feature.local_network

import android.content.Intent
import android.graphics.Bitmap
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StScreen
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.stTokens
import com.securetalk.core.network.util.QrBitmap
import kotlinx.coroutines.delay

/**
 * «یک صفحه برای همهٔ آفلاین» — بدون هیچ صفحهٔ واسطه.
 *
 * مسیرهای قدیمی ۴–۵ مرحله‌ای (تنظیم میزبان ← روشن کردن سرویس ← ساخت کانال ← انتخاب کانال ←
 * ساخت QR، یا ورود مهمان ← جستجوی میزبان ← انتخاب میزبان ← انتخاب کانال ← منتظر تأیید ← بازگشت
 * به خانهٔ آنلاین) همگی به این یک صفحه تبدیل شده‌اند:
 *
 *  ۱) «شروع گروه آفلاین» — یک لمس: سرویس + کانال + QR به‌صورت خودکار آماده می‌شوند و همان
 *     لحظه یک دکمهٔ بزرگ «ورود به گفتگو و صحبت» و فهرست درخواست‌های تأیید کنار QR هستند.
 *  ۲) «گروه‌های نزدیک» — خودکار جستجو می‌شوند؛ یک لمس روی نام گروه درخواست ورود می‌فرستد
 *     و پس از تأیید مستقیم وارد صفحهٔ PTT همان کانال می‌شود (نه خانهٔ آنلاین).
 *  ۳) «اسکن QR» — یک دکمه که دوربین را باز می‌کند.
 */
@Composable
fun OfflineHubScreen(
    onBack: () -> Unit,
    onEnterChannel: (String, String) -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    initialPayload: String = "",
    initialNotice: String? = null,
    viewModel: LocalNetworkViewModel = hiltViewModel(),
) {
    val running by viewModel.hostRunning.collectAsState()
    val channels by viewModel.channels.collectAsState()
    val inviteQr by viewModel.inviteQr.collectAsState()
    val pending by viewModel.pendingJoins.collectAsState()
    val roster by viewModel.roster.collectAsState()
    val revoked by viewModel.revoked.collectAsState()
    val error by viewModel.error.collectAsState()
    val hosts by viewModel.hosts.collectAsState()
    val status by viewModel.joinStatus.collectAsState()
    val lastJoined by viewModel.lastJoined.collectAsState()
    val joiningLabel by viewModel.joiningLabel.collectAsState()
    val quickHostId by viewModel.quickHostChannelId.collectAsState()
    val startingGroup by viewModel.startingGroup.collectAsState()
    val voiceChannel by viewModel.hostVoiceChannel.collectAsState()
    val probing by viewModel.probing.collectAsState()
    val hasLan by viewModel.hasLanAddress.collectAsState()

    val t = stTokens()
    val context = LocalContext.current

    var showPaste by rememberSaveable { mutableStateOf(false) }
    var pasteText by rememberSaveable { mutableStateOf("") }
    var showHelp by rememberSaveable { mutableStateOf(false) }
    var showManage by rememberSaveable { mutableStateOf(false) }
    var newExtraName by rememberSaveable { mutableStateOf("") }
    var deepLinkHandled by rememberSaveable { mutableStateOf(false) }
    var notice by rememberSaveable(initialNotice) { mutableStateOf(initialNotice) }

    // Deep-linked QR payload joins once without needing another tap.
    LaunchedEffect(initialPayload) {
        if (!deepLinkHandled && initialPayload.isNotBlank()) {
            deepLinkHandled = true
            viewModel.joinByQrPayload(initialPayload.trim())
        }
    }

    // Auto-open the exact local channel once host approves us.
    LaunchedEffect(lastJoined) {
        val joined = lastJoined
        if (joined != null) {
            viewModel.consumeLastJoined()
            onEnterChannel(joined.first, joined.second)
        }
    }

    // Discover nearby groups immediately on entering the screen.
    LaunchedEffect(Unit) { viewModel.probe() }

    // Live search while the user is idle on the hub: re-probe every 10 s.
    // LaunchedEffect is cancelled immediately when the screen is left or the
    // join flow starts (status != Idle).
    LaunchedEffect(status) {
        if (status is LocalJoinStatus.Idle) {
            while (true) {
                delay(10_000)
                viewModel.probe()
            }
        }
    }

    val targetChannel = channels.firstOrNull { it.id.value == quickHostId }
        ?: channels.firstOrNull { it.isLocal }

    // QR appears automatically as soon as the server is bound and a channel exists.
    LaunchedEffect(running, targetChannel?.id) {
        if (running && targetChannel != null) {
            viewModel.renderInviteQr(targetChannel.id.value, targetChannel.name)
        }
    }

    // Keep connected-member count fresh on the host screen.
    LaunchedEffect(running, targetChannel?.id) {
        val ch = targetChannel ?: return@LaunchedEffect
        while (running) {
            viewModel.refreshRoster(ch.id.value)
            delay(3_000)
        }
    }

    val inJoinFlow = when (status) {
        is LocalJoinStatus.Connecting,
        is LocalJoinStatus.WaitingApproval,
        is LocalJoinStatus.Approved,
        is LocalJoinStatus.Denied,
        -> true
        else -> false
    }

    StScreen {
        StTopBar(
            title = "آفلاین (بی‌سیم)",
            onBack = onBack,
            trailing = {
                if (running) {
                    StChip(text = "گروه شما فعال", accent = t.emerald)
                }
            },
        )

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp),
        ) {
            notice?.let { msg ->
                StCard(Modifier.fillMaxWidth(), accent = t.txRed) {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            msg,
                            color = t.txRed,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = { notice = null }) { Text("بستن") }
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            when {
                // ---- HOSTING: QR + one-tap talk + inline approvals -------------------
                running && targetChannel != null -> {
                    Text(
                        "گروه بی‌سیم شما روشن است",
                        style = MaterialTheme.typography.headlineSmall,
                        color = t.emerald,
                    )
                    Text(
                        "از گوشی‌های دیگر این QR را اسکن کنید یا نام گروه را در فهرست پیدا و انتخاب کنند.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                    Spacer(Modifier.height(12.dp))

                    StCard(Modifier.fillMaxWidth(), accent = t.emerald) {
                        inviteQr?.let { payload ->
                            val bitmap: Bitmap = remember(payload) { QrBitmap.generate(payload, 512) }
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                Image(
                                    bitmap = bitmap.asImageBitmap(),
                                    contentDescription = "کد QR دعوت گروه آفلاین",
                                    modifier = Modifier.size(216.dp),
                                )
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "کانال: ${targetChannel.name}",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.align(Alignment.CenterHorizontally),
                            )
                        }

                        Spacer(Modifier.height(14.dp))
                        StButton(
                            if (voiceChannel == targetChannel.id.value) "بازگشت به گفتگو و صحبت" else "ورود به گفتگو و صحبت",
                            {
                                viewModel.hostJoinChannel(targetChannel.id.value, targetChannel.name) {
                                    onEnterChannel(targetChannel.id.value, targetChannel.name)
                                }
                            },
                            Modifier.fillMaxWidth(),
                        )
                    }

                    // Pending approvals — inline, never another screen.
                    if (pending.isNotEmpty()) {
                        Spacer(Modifier.height(14.dp))
                        StCard(Modifier.fillMaxWidth(), accent = t.amber) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    "درخواست ورود (${pending.size.toPersianDigits()})",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = t.amber,
                                )
                                if (pending.size > 1) {
                                    TextButton(onClick = { pending.forEach { viewModel.approve(it.requestId) } }) {
                                        Text("تأیید همه")
                                    }
                                }
                            }
                            pending.forEach { req ->
                                Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                                    Text(req.displayName, style = MaterialTheme.typography.bodyLarge)
                                    Text(
                                        "می‌خواهد وارد «${req.channelName}» شود",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = t.greyText,
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        StButton(
                                            "تأیید ورود",
                                            { viewModel.approve(req.requestId) },
                                            Modifier.weight(1f),
                                            compact = true,
                                        )
                                        StButton(
                                            "رد",
                                            { viewModel.deny(req.requestId) },
                                            Modifier.weight(0.5f),
                                            style = StButtonStyle.Ghost,
                                            compact = true,
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    val members = roster[targetChannel.id.value].orEmpty()
                    Text(
                        "${members.size.toPersianDigits()} عضو در این کانال متصل است",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )

                    // Secondary management: collapsed by default.
                    TextButton(onClick = { showManage = !showManage }) {
                        Text(if (showManage) "بستن مدیریت گروه" else "مدیریت گروه و اعضا")
                    }
                    if (showManage) {
                        if (channels.size > 1) {
                            Text("تغییر کانال:", style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(6.dp))
                            channels.forEach { ch ->
                                StCard(
                                    Modifier.fillMaxWidth().padding(vertical = 3.dp),
                                    accent = if (ch.id.value == targetChannel.id.value) t.emerald else null,
                                    onClick = {
                                        viewModel.renderInviteQr(ch.id.value, ch.name)
                                        viewModel.hostJoinChannel(ch.id.value, ch.name) {}
                                    },
                                ) {
                                    Text(ch.name, style = MaterialTheme.typography.bodyMedium)
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            androidx.compose.material3.OutlinedTextField(
                                value = newExtraName,
                                onValueChange = { newExtraName = it },
                                label = { Text("نام کانال دیگر") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            StButton(
                                "ساخت",
                                {
                                    viewModel.createLocalChannel(newExtraName)
                                    newExtraName = ""
                                },
                                compact = true,
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        members.filter { !it.host }.forEach { m ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(m.displayName, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                TextButton(onClick = { viewModel.revoke(targetChannel.id.value, m.deviceId) }) {
                                    Text("قطع", color = t.txRed)
                                }
                            }
                        }
                        val cut = revoked[targetChannel.id.value].orEmpty()
                        cut.forEach { devId ->
                            Row(
                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text("دستگاه ${devId.take(8)}… (قطع‌شده)", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f), color = t.greyText)
                                TextButton(onClick = { viewModel.restore(targetChannel.id.value, devId) }) { Text("بازگردانی") }
                            }
                        }
                    }

                    Spacer(Modifier.height(16.dp))
                    StButton(
                        "ترک گروه / توقف گروه",
                        {
                            viewModel.stopHost {
                                onStopService()
                                onBack()
                            }
                        },
                        Modifier.fillMaxWidth(),
                        style = StButtonStyle.Danger,
                    )
                    Spacer(Modifier.height(20.dp))
                }

                // ---- JOINING / WAITING: single clear status card ----------------------
                inJoinFlow -> {
                    Spacer(Modifier.height(24.dp))
                    StCard(Modifier.fillMaxWidth(), accent = if (status is LocalJoinStatus.Denied) t.txRed else t.teal) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(
                                when (status) {
                                    is LocalJoinStatus.Connecting -> "در حال اتصال به گروه…"
                                    is LocalJoinStatus.WaitingApproval -> "منتظر تأیید میزبان"
                                    is LocalJoinStatus.Approved -> "تأیید شد — ورود به گفتگو…"
                                    is LocalJoinStatus.Denied -> "ورود رد شد"
                                    else -> "در حال اتصال…"
                                },
                                style = MaterialTheme.typography.titleLarge,
                                color = if (status is LocalJoinStatus.Denied) t.txRed else t.teal,
                            )
                            joiningLabel?.let {
                                Spacer(Modifier.height(6.dp))
                                Text(it, style = MaterialTheme.typography.bodyMedium, color = t.greyText)
                            }
                            if (status !is LocalJoinStatus.Denied) {
                                Spacer(Modifier.height(16.dp))
                                CircularProgressIndicator(color = t.teal)
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    "گوشی میزبان باید روی «تأیید» بزند. (اگر میزبان داخل کانال است، نوار تأیید بالای صفحه‌اش را می‌بیند.)",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = t.greyText,
                                )
                            } else {
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    (status as LocalJoinStatus.Denied).reason,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = t.txRed,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    StButton(
                        if (status is LocalJoinStatus.Denied) "بازگشت و تلاش دوباره" else "انصراف",
                        { viewModel.resetJoinFlow() },
                        Modifier.fillMaxWidth(),
                        style = StButtonStyle.Ghost,
                    )
                }

                // ---- IDLE: three choices on ONE screen --------------------------------
                else -> {
                    if (!hasLan) {
                        StCard(Modifier.fillMaxWidth(), accent = t.amber) {
                            Text(
                                "به وای‌فای یا هات‌اسپات وصل نیستی — برای دیده‌شدن توسط بقیه اول وای‌فای را روشن کن",
                                style = MaterialTheme.typography.bodyMedium,
                                color = t.amber,
                            )
                            Spacer(Modifier.height(8.dp))
                            StButton(
                                "تنظیمات وای‌فای",
                                {
                                    runCatching {
                                        context.startActivity(
                                            Intent(Settings.ACTION_WIFI_SETTINGS)
                                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                        )
                                    }.onFailure {
                                        runCatching {
                                            context.startActivity(
                                                Intent(Settings.ACTION_SETTINGS)
                                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                            )
                                        }
                                    }
                                },
                                Modifier.fillMaxWidth(),
                                style = StButtonStyle.Ghost,
                                compact = true,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    Text(
                        "بی‌سیم بدون اینترنت",
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "همهٔ گوشی‌ها باید به یک وای‌فای یا هات‌اسپات مشترک وصل باشند. یکی از سه راه زیر را انتخاب کنید:",
                        style = MaterialTheme.typography.bodyMedium,
                        color = t.greyText,
                    )
                    Spacer(Modifier.height(14.dp))

                    // 1) Start a group — one tap, QR auto-generated
                    StCard(Modifier.fillMaxWidth(), accent = t.emerald) {
                        Text("۱) گروه بساز (میزبان شو)", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "یک دکمه می‌زنید؛ کانال و QR دعوت خودکار ساخته می‌شوند و شما مستقیم آمادهٔ صحبتید.",
                            style = MaterialTheme.typography.bodySmall,
                            color = t.greyText,
                        )
                        Spacer(Modifier.height(12.dp))
                        StButton(
                            if (startingGroup) "در حال آماده‌سازی گروه…" else "شروع گروه آفلاین",
                            { viewModel.startQuickGroup(onStartService) },
                            Modifier.fillMaxWidth(),
                            enabled = !startingGroup,
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    // 2) Nearby groups — auto-discovered, one tap to join
                    StCard(Modifier.fillMaxWidth(), accent = t.teal) {
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("۲) پیوستن به گروه‌های نزدیک", style = MaterialTheme.typography.titleMedium)
                            TextButton(onClick = { viewModel.probe() }, enabled = !probing) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    if (probing) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(14.dp),
                                            strokeWidth = 2.dp,
                                            color = t.teal,
                                        )
                                    }
                                    Text("بازنگری")
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        if (hosts.isEmpty()) {
                            Text(
                                "فعلاً گروهی پیدا نشد. اگر گروهی روی همان وای‌فای/هات‌اسپات روشن شده، چند ثانیه صبر کنید یا «بازنگری» را بزنید.",
                                style = MaterialTheme.typography.bodySmall,
                                color = t.greyText,
                            )
                        } else {
                            hosts.forEach { host ->
                                StCard(
                                    Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                    accent = t.teal,
                                    onClick = { viewModel.joinHostFirstChannel(host) },
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(host.hostName, style = MaterialTheme.typography.titleSmall)
                                        Text("ورود ←", style = MaterialTheme.typography.labelLarge, color = t.emerald)
                                    }
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(14.dp))

                    // 3) Scan QR — one button opens the camera directly
                    StCard(Modifier.fillMaxWidth()) {
                        Text("۳) اسکن کد QR دعوت", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(10.dp))
                        QrScanButton(
                            onScanned = { viewModel.joinByQrPayload(it) },
                            onCameraDenied = { viewModel.reportCameraDenied() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(onClick = { showPaste = !showPaste }) {
                            Text(if (showPaste) "بستن ورود متنی" else "ورود با متن کد (به‌جای دوربین)")
                        }
                        if (showPaste) {
                            androidx.compose.material3.OutlinedTextField(
                                value = pasteText,
                                onValueChange = { pasteText = it },
                                label = { Text("متن دعوت securetalk://…") },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            Spacer(Modifier.height(8.dp))
                            StButton(
                                "ورود",
                                { viewModel.joinByQrPayload(pasteText.trim()) },
                                Modifier.fillMaxWidth(),
                                enabled = pasteText.isNotBlank(),
                            )
                        }
                    }

                    TextButton(onClick = { showHelp = !showHelp }) {
                        Text(if (showHelp) "بستن راهنمای شبکه" else "میزبان یا مهمان پیدا نمی‌شود؟ راهنمای وای‌فای و هات‌اسپات")
                    }
                    if (showHelp) {
                        StCard(Modifier.fillMaxWidth(), accent = t.amber) {
                            Text(
                                "۱. یکی از گوشی‌ها هات‌اسپات وای‌فای را روشن کند و سایر گوشی‌ها به آن وصل شوند (یا همه به یک وای‌فای متصل شوند).\n" +
                                    "۲. فقط کسی که هات‌اسپات را روشن کرده «شروع گروه آفلاین» را بزند و بقیه «ورود» یا اسکن QR بکنند.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            Spacer(Modifier.height(10.dp))
                            StButton(
                                "باز کردن تنظیمات وای‌فای گوشی",
                                {
                                    runCatching {
                                        context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }.onFailure {
                                        runCatching { context.startActivity(Intent(Settings.ACTION_SETTINGS)) }
                                    }
                                },
                                Modifier.fillMaxWidth(),
                                style = StButtonStyle.Ghost,
                            )
                        }
                    }
                }
            }

            error?.let {
                Spacer(Modifier.height(10.dp))
                StCard(Modifier.fillMaxWidth(), accent = t.txRed) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(it, color = t.txRed, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                        TextButton(onClick = { viewModel.clearError() }) { Text("بستن") }
                    }
                }
            }
            Spacer(Modifier.height(28.dp))
        }
    }
}

@Composable
private fun QrScanButton(
    onScanned: (String) -> Unit,
    onCameraDenied: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resultLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val text = result.contents
        if (!text.isNullOrBlank()) onScanned(text.trim())
    }
    val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            resultLauncher.launch(qrScanOptions())
        } else {
            onCameraDenied()
        }
    }
    val context = LocalContext.current
    StButton(
        "باز کردن دوربین و اسکن QR",
        {
            val granted = ContextCompat.checkSelfPermission(context, android.Manifest.permission.CAMERA) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
            if (granted) resultLauncher.launch(qrScanOptions())
            else cameraPermission.launch(android.Manifest.permission.CAMERA)
        },
        modifier,
    )
}

private fun qrScanOptions(): ScanOptions = ScanOptions()
    .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
    .setPrompt("کد QR روی صفحهٔ گوشی میزبان را داخل کادر بگیرید")
    .setBeepEnabled(false)
    .setOrientationLocked(false)
    .setBarcodeImageEnabled(false)

private fun Int.toPersianDigits(): String {
    val fa = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
    return toString().map { if (it.isDigit()) fa[it - '0'] else it }.joinToString("")
}
