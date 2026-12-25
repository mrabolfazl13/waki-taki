package com.securetalk.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.common.domain.ConnectionMonitor
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StColors
import com.securetalk.core.design.StChip
import com.securetalk.core.design.StTopBar
import com.securetalk.core.design.labelFa
import com.securetalk.core.design.stTokens
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject

data class DiagEntry(val timestampMs: Long, val text: String)

@HiltViewModel
class DiagnosticsViewModel @Inject constructor(
    private val connectionMonitor: ConnectionMonitor,
) : ViewModel() {

    val connectionState: StateFlow<ConnectionState> = connectionMonitor.state

    private val _log = MutableStateFlow<List<DiagEntry>>(emptyList())
    val log: StateFlow<List<DiagEntry>> = _log.asStateFlow()

    private val format = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    init {
        viewModelScope.launch {
            connectionMonitor.transitions.collect { transition ->
                when (transition) {
                    is com.securetalk.core.common.domain.ConnectionTransition.Changed -> append(
                        "state ${transition.from.name} -> ${transition.to.name}",
                    )
                    is com.securetalk.core.common.domain.ConnectionTransition.RequiresUserDecision -> append(
                        "USER DECISION REQUIRED: ${transition.reason} (hosts: ${transition.localHosts.map { "${it.address}:${it.port}" }})",
                    )
                }
            }
        }
    }

    private fun append(text: String) {
        _log.value = listOf(DiagEntry(System.currentTimeMillis(), text)) + _log.value.take(99)
    }

    fun probeLocalHosts() {
        viewModelScope.launch {
            append("probing local hosts via NSD (${NsdProbeLabels.SERVICE_TYPE})...")
            connectionMonitor.probeLocalHosts()
            val hosts = connectionMonitor.localHosts.value
            append("discovered ${hosts.size} host(s): ${hosts.joinToString { "${it.hostName} ${it.address}:${it.port}" }}")
        }
    }
}

object NsdProbeLabels {
    const val SERVICE_TYPE = "_securetalk._tcp"
}

/** Diagnostics screen: §8 transition log + manual NSD probe + targets (§9). */
@Composable
fun DiagnosticsScreen(
    onBack: () -> Unit = {},
    viewModel: DiagnosticsViewModel = hiltViewModel(),
) {
    val state by viewModel.connectionState.collectAsState()
    val log by viewModel.log.collectAsState()

    val t = stTokens()
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        StTopBar(
            title = "عیب‌یابی",
            onBack = onBack,
            trailing = {
                StChip(
                    state.labelFa(),
                    accent = if (state == ConnectionState.ONLINE_CONNECTED) t.emerald else t.amber,
                )
            },
        )
        Spacer(Modifier.height(4.dp))
        StCard(Modifier.padding(horizontal = 16.dp), accent = t.teal) {
            Column(Modifier.padding(16.dp)) {
                Text("اهداف کارایی (بند ۹)", style = MaterialTheme.typography.labelLarge)
                Text(
                    "تأخیر محلی p95 ‏≤ ۲۵۰ms · اینترنت ≤ ۵۰۰ms · گرفتن کف صحبت ≤ ۳۰۰ms.\n" +
                        "مقادیر اندازه‌گیری‌شده در docs/TEST_RESULTS.md ثبت می‌شود؛ اندازه‌گیری " +
                        "روی گوشی هنوز انجام نشده (تأییدنشده).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = StColors.GreyText,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        StButton("جستجوی میزبان محلی (NSD)", viewModel::probeLocalHosts, Modifier.padding(horizontal = 16.dp).fillMaxWidth(), style = com.securetalk.core.design.StButtonStyle.Ghost)
        Spacer(Modifier.height(12.dp))
        StCard(Modifier.padding(horizontal = 16.dp)) {
            Text("گزارش رویدادها", style = MaterialTheme.typography.labelLarge, color = t.greyText)
            Spacer(Modifier.height(8.dp))
            if (log.isEmpty()) {
                Text(
                    "هنوز رویدادی ثبت نشده. تغییرات اتصال هنگام تغییر شبکه اینجا ظاهر می‌شوند.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = t.greyText,
                )
            }
            log.forEach { entry ->
                Text(
                    "${java.text.SimpleDateFormat("HH:mm:ss.SSS", Locale.US).format(Date(entry.timestampMs))}  ${entry.text}",
                    style = MaterialTheme.typography.labelSmall,
                    color = t.greyText,
                )
            }
        }
        Spacer(Modifier.height(16.dp))
    }
}
