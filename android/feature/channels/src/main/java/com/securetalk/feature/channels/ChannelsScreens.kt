package com.securetalk.feature.channels

import android.graphics.Bitmap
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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.common.domain.ChannelManager
import com.securetalk.core.common.model.ChannelId
import com.securetalk.core.common.model.ChannelInfo
import com.securetalk.core.common.model.InvitePayload
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StColors
import com.securetalk.core.design.StTextField
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.stTokens
import com.securetalk.core.network.util.QrBitmap
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class ChannelsViewModel @Inject constructor(
    private val channelManager: ChannelManager,
) : ViewModel() {

    val channels: StateFlow<List<ChannelInfo>> = channelManager.channels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _createdInvite = MutableStateFlow<InvitePayload?>(null)
    val createdInvite: StateFlow<InvitePayload?> = _createdInvite.asStateFlow()

    private val _joinResult = MutableStateFlow<ChannelInfo?>(null)
    val joinResult: StateFlow<ChannelInfo?> = _joinResult.asStateFlow()

    fun createChannel(name: String) {
        if (name.isBlank() || _busy.value) return
        _busy.value = true
        _error.value = null
        _joinResult.value = null
        viewModelScope.launch {
            channelManager.createChannel(name.trim())
                .onSuccess { _joinResult.value = it }
                .onFailure { _error.value = it.message ?: "ساخت کانال ناموفق بود؛ اتصال را بررسی کنید" }
            _busy.value = false
        }
    }

    fun join(code: String) {
        if (code.isBlank() || _busy.value) return
        _busy.value = true
        _error.value = null
        _joinResult.value = null
        viewModelScope.launch {
            channelManager.joinChannel(code.trim())
                .onSuccess { _joinResult.value = it }
                .onFailure { _error.value = it.message ?: "دعوت نامعتبر است یا سرور در دسترس نیست" }
            _busy.value = false
        }
    }

    /** Clear the one-shot result after navigating so returning never re-navigates. */
    fun consumeJoinResult() {
        _joinResult.value = null
    }

    fun createInvite(channelId: String) {
        _busy.value = true
        viewModelScope.launch {
            channelManager.createInvite(ChannelId(channelId))
                .onSuccess { _createdInvite.value = it }
                .onFailure { _error.value = it.message }
            _busy.value = false
        }
    }

    fun clearError() {
        _error.value = null
    }
}

@Composable
fun CreateChannelScreen(
    onCreated: (String, String) -> Unit,
    onBack: () -> Unit = {},
    viewModel: ChannelsViewModel = hiltViewModel(),
) {
    val joinResult by viewModel.joinResult.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var name by remember { mutableStateOf("") }

    Column(
        Modifier
            .fillMaxSize()
            .padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        StTopBar(title = "ساخت کانال", onBack = onBack)
        Spacer(Modifier.height(8.dp))
        StCard(Modifier.padding(horizontal = 16.dp)) {
            StTextField(value = name, onValueChange = { name = it }, label = "نام کانال")
            Spacer(Modifier.height(12.dp))
            viewModel.error.collectAsState().value?.let {
                Text(it, color = stTokens().txRed)
                Spacer(Modifier.height(8.dp))
            }
            StButton(
                "ساخت",
                { viewModel.createChannel(name) },
                enabled = name.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    LaunchedEffect(joinResult) {
        joinResult?.let {
            viewModel.consumeJoinResult()
            onCreated(it.id.value, it.name)
        }
    }
}

@Composable
fun JoinChannelScreen(
    prefillCode: String = "",
    onJoined: (String, String) -> Unit,
    onBack: () -> Unit = {},
    viewModel: ChannelsViewModel = hiltViewModel(),
) {
    val joinResult by viewModel.joinResult.collectAsState()
    val busy by viewModel.busy.collectAsState()
    var code by remember { mutableStateOf(prefillCode) }

    Column(
        Modifier
            .fillMaxSize()
            .padding(vertical = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        StTopBar(title = "ورود با دعوت", onBack = onBack)
        Spacer(Modifier.height(8.dp))
        StCard(Modifier.padding(horizontal = 16.dp)) {
            StTextField(
                value = code,
                onValueChange = { code = it },
                label = "کد دعوت یا محتوای QR",
                placeholder = "WT-… یا محتوای کد",
            )
            Spacer(Modifier.height(12.dp))
            viewModel.error.collectAsState().value?.let {
                Text(it, color = stTokens().txRed)
                Spacer(Modifier.height(8.dp))
            }
            StButton(
                "ورود به کانال",
                { viewModel.join(code) },
                enabled = code.isNotBlank() && !busy,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    LaunchedEffect(joinResult) {
        joinResult?.let {
            viewModel.consumeJoinResult()
            onJoined(it.id.value, it.name)
        }
    }
}

/** Channel invite screen: QR + code (§5 invites endpoint / local QR payload). */
@Composable
fun ChannelInviteScreen(
    channelId: String,
    onDone: () -> Unit = {},
    onBack: () -> Unit = {},
    viewModel: ChannelsViewModel = hiltViewModel(),
) {
    val invite by viewModel.createdInvite.collectAsState()
    val t = stTokens()

    LaunchedEffect(channelId) {
        viewModel.createInvite(channelId)
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        StTopBar(title = "دعوت به کانال", onBack = onBack)
        Spacer(Modifier.height(16.dp))
        val payload = invite?.qrPayload
        if (payload != null) {
            val bitmap: Bitmap = remember(payload) { QrBitmap.generate(payload, 512) }
            StCard(Modifier.padding(horizontal = 16.dp), accent = t.emerald) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "کد QR دعوت",
                    modifier = Modifier
                        .size(240.dp)
                        .align(Alignment.CenterHorizontally),
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        invite?.let {
            val context = androidx.compose.ui.platform.LocalContext.current
            val link = "https://wakitaki.sadsirco.ir/join/${it.inviteCode}"
            StCard(Modifier.padding(horizontal = 16.dp)) {
                Text("کد دعوت", style = MaterialTheme.typography.labelLarge, color = t.greyText)
                Text(it.inviteCode, style = MaterialTheme.typography.headlineMedium, color = t.emerald)
                Spacer(Modifier.height(6.dp))
                Text(
                    "لینک، کد یا QR را به اشتراک بگذارید؛ اعضا با هر سه راه وارد می‌شوند. حداکثر ۲۰ عضو در هر کانال.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = t.greyText,
                )
                Spacer(Modifier.height(10.dp))
                StButton(
                    "اشتراک لینک دعوت",
                    {
                        val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(
                                android.content.Intent.EXTRA_TEXT,
                                "به گفتگوی خصوصی ما در WakiTaki بپیوند: $link",
                            )
                        }
                        runCatching {
                            context.startActivity(
                                android.content.Intent.createChooser(send, "اشتراک دعوت"),
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    style = com.securetalk.core.design.StButtonStyle.Ghost,
                    compact = true,
                )
            }
        }
        Spacer(Modifier.height(20.dp))
        StButton("تمام", onDone, Modifier.padding(horizontal = 16.dp).fillMaxWidth())
    }
}
