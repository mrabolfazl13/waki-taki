package com.securetalk.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.TextButton
import com.securetalk.core.common.domain.AudioEngine
import com.securetalk.core.common.domain.CommunicationTransport
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.domain.PushToTalkController
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.database.data.SettingsRepository
import com.securetalk.core.design.StAvatar
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StColors
import com.securetalk.core.design.StSectionLabel
import com.securetalk.core.design.StSwitch
import com.securetalk.core.design.StTextField
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.labelFa
import com.securetalk.core.design.stTokens
import com.securetalk.core.network.impl.AuthRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Normalizes user-entered server URLs to a clean http(s) origin (no trailing /api/v1). */
fun normalizeServerUrl(raw: String): String = SettingsRepository.normalizeServerUrl(raw)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val auth: AuthRepository,
    val connectionMonitor: ConnectionMonitor,
    private val ptt: PushToTalkController,
    private val audioEngine: AudioEngine,
    private val transport: CommunicationTransport,
) : ViewModel() {

    val settingsFlow: StateFlow<SettingsRepository.Settings> =
        settings.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsRepository.Settings())

    val session: StateFlow<com.securetalk.core.network.impl.SessionInfo> = auth.session

    private val _saving = MutableStateFlow(false)
    val saving: StateFlow<Boolean> = _saving.asStateFlow()

    private val _savedMessage = MutableStateFlow<String?>(null)
    val savedMessage: StateFlow<String?> = _savedMessage.asStateFlow()
    private var toastJob: Job? = null

    private fun showSaved(text: String) {
        _savedMessage.value = text
        toastJob?.cancel()
        toastJob = viewModelScope.launch {
            delay(2_500)
            _savedMessage.value = null
        }
    }

    fun setDisplayName(name: String) = viewModelScope.launch {
        if (_saving.value) return@launch
        _saving.value = true
        runCatching { settings.setDisplayName(name.trim()) }
            .onSuccess { showSaved("نام ذخیره شد ✓") }
            .onFailure { showSaved("ذخیره ناموفق بود") }
        _saving.value = false
    }

    fun setApiBaseUrl(url: String) = viewModelScope.launch {
        if (_saving.value) return@launch
        _saving.value = true
        val normalized = normalizeServerUrl(url)
        runCatching { settings.setApiBaseUrl(normalized) }
            .onSuccess { showSaved("آدرس سرور ذخیره شد: $normalized") }
            .onFailure { showSaved("ذخیره آدرس ناموفق بود") }
        _saving.value = false
    }

    fun setDefaultSpeaker(value: Boolean) = viewModelScope.launch { settings.setDefaultSpeaker(value) }
    fun setDiagnostics(value: Boolean) = viewModelScope.launch { settings.setDiagnosticsEnabled(value) }

    fun logout(onDone: () -> Unit) {
        viewModelScope.launch {
            // Stop audio capture/playback, floor lease and sockets BEFORE clearing
            // the session token; otherwise PttSessionService kept holding the mic.
            runCatching { ptt.release() }
            runCatching { audioEngine.stopCapture() }
            runCatching { audioEngine.stopPlayback() }
            runCatching { transport.disconnect() }
            runCatching { auth.logout() }
            onDone()
        }
    }
}

/** Settings: identity, account, network, audio and privacy in tidy sections. */
@Composable
fun SettingsScreen(
    onLogout: () -> Unit,
    onGoDevices: () -> Unit,
    onGoDiagnostics: () -> Unit,
    onGoSecurity: () -> Unit,
    onBack: () -> Unit = {},
    onStopPttService: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settingsFlow.collectAsState()
    var name by remember(settings.displayName) { mutableStateOf(settings.displayName) }
    var url by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    val connection by viewModel.connectionMonitor.state.collectAsState()
    val session by viewModel.session.collectAsState()
    val saving by viewModel.saving.collectAsState()
    val savedMessage by viewModel.savedMessage.collectAsState()
    var confirmLogout by remember { mutableStateOf(false) }
    val t = stTokens()
    val online = connection == ConnectionState.ONLINE_CONNECTED

    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        StTopBar(title = "تنظیمات", onBack = onBack)

        // ---- identity ------------------------------------------------------------
        StCard(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            accent = if (online) t.emerald else t.txRed,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StAvatar(session.displayName.ifBlank { settings.displayName }, size = 46.dp)
                Column(Modifier.weight(1f)) {
                    Text(
                        session.displayName.ifBlank { settings.displayName.ifBlank { "بدون ورود" } },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        "وضعیت اتصال: ${connection.labelFa()}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (online) t.emerald else t.greyText,
                    )
                }
            }
        }

        StSectionLabel("حساب")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            StTextField(value = name, onValueChange = { name = it }, label = "نام نمایشی")
            Spacer(Modifier.height(10.dp))
            StButton("ذخیره نام", { viewModel.setDisplayName(name) }, enabled = !saving, compact = true)
        }

        StSectionLabel("شبکه")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            StTextField(value = url, onValueChange = { url = it }, label = "آدرس سرور")
            Text(
                "آدرس خالص دامنه کافی است؛ /api/v1 در صورت نیاز خودکار اضافه می‌شود.",
                style = MaterialTheme.typography.labelSmall,
                color = t.greyText,
            )
            Spacer(Modifier.height(10.dp))
            StButton("ذخیره سرور", { viewModel.setApiBaseUrl(url) }, enabled = !saving, compact = true)
        }

        savedMessage?.let { msg ->
            Spacer(Modifier.height(8.dp))
            Text(
                msg,
                color = t.emerald,
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        Row(
            Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StButton("دستگاه‌ها", onGoDevices, style = StButtonStyle.Ghost, compact = true)
            StButton("عیب‌یابی", onGoDiagnostics, style = StButtonStyle.Ghost, compact = true)
            StButton("امنیت", onGoSecurity, style = StButtonStyle.Ghost, compact = true)
        }

        StSectionLabel("صدا و حریم خصوصی")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("پیش‌فرض: بلندگو هنگام صحبت", style = MaterialTheme.typography.bodyLarge)
                    Text("ارسال صدا به بلندگوی گوشی", style = MaterialTheme.typography.labelSmall, color = t.greyText)
                }
                StSwitch(checked = settings.defaultSpeaker, onCheckedChange = viewModel::setDefaultSpeaker)
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text("گردآوری عیب‌یابی", style = MaterialTheme.typography.bodyLarge)
                    Text("ذخیره محلی تغییرات اتصال", style = MaterialTheme.typography.labelSmall, color = t.greyText)
                }
                StSwitch(checked = settings.diagnosticsEnabled, onCheckedChange = viewModel::setDiagnostics)
            }
        }

        Spacer(Modifier.height(16.dp))
        StButton(
            "خروج از حساب",
            { confirmLogout = true },
            Modifier.padding(horizontal = 16.dp).fillMaxWidth(),
            style = StButtonStyle.Danger,
        )
        Spacer(Modifier.height(24.dp))
    }

    if (confirmLogout) {
        AlertDialog(
            onDismissRequest = { confirmLogout = false },
            title = { Text("خروج از حساب؟") },
            text = { Text("اتصال صدا و سرویس پیش‌زمینه متوقف می‌شوند و برای استفادهٔ دوباره باید دوباره وارد حساب شوید.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmLogout = false
                        onStopPttService()
                        viewModel.logout(onLogout)
                    },
                ) { Text("خروج", color = t.txRed) }
            },
            dismissButton = {
                TextButton(onClick = { confirmLogout = false }) { Text("انصراف") }
            },
        )
    }
}

/** Audio settings: codec + audio path documentation and speaker toggle. */
@Composable
fun AudioSettingsScreen(
    onBack: () -> Unit = {},
    viewModel: SettingsViewModel = hiltViewModel(),
) {
    val settings by viewModel.settingsFlow.collectAsState()
    val t = stTokens()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        StTopBar(title = "صدا", onBack = onBack)
        StSectionLabel("کدک")
        StCard(Modifier.padding(horizontal = 16.dp), accent = t.teal) {
            Text(
                "IMA ADPCM مونو ۴۸ کیلوهرتز با فریم‌های مستقل ۲۰ میلی‌ثانیه (بدون وابستگی به MediaCodec " +
                    "و بدون تأخیر اولیهٔ راه‌اندازی). هر فریم بدون نیاز به فریم قبلی رمزگشایی می‌شود.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        StSectionLabel("مسیر صوتی")
        StCard(Modifier.padding(horizontal = 16.dp), accent = t.emerald) {
            Text(
                "ضبط از مسیر VOICE_COMMUNICATION (حذف اکو و نویز سیستمی)، مونو ۴۸ کیلوهرتز، فریم‌های ۲۰ میلی‌ثانیه. " +
                    "پخش با AudioTrack کم‌تأخیر و بافر جیتر انطباقی (حداکثر ۴۰۰ میلی‌ثانیه) و " +
                    "پوشانش گم‌شدن بسته بر پایه سکوت است.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        StSectionLabel("خروجی")
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text("پیش‌فرض: بلندگو", style = MaterialTheme.typography.bodyLarge)
                StSwitch(checked = settings.defaultSpeaker, onCheckedChange = viewModel::setDefaultSpeaker)
            }
        }
        Spacer(Modifier.height(24.dp))
    }
}
