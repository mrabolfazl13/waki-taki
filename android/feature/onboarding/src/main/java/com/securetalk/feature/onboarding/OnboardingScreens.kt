package com.securetalk.feature.onboarding

import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.database.data.SettingsRepository
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StButtonStyle
import com.securetalk.core.design.StCard
import com.securetalk.core.design.StColors
import com.securetalk.core.design.stTokens
import com.securetalk.core.permissions.RequestPermissions
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val settings: SettingsRepository,
) : ViewModel() {

    val onboarded = settings.settings

    fun completeOnboarding() {
        viewModelScope.launch { settings.setOnboarded(true) }
    }

    private val _step = MutableStateFlow(0)
    val step: StateFlow<Int> = _step.asStateFlow()

    fun nextStep() {
        _step.value = (_step.value + 1).coerceAtMost(2)
    }
}

/** Screen 1/3: Welcome — brand hero, security pitch, single primary action. */
@Composable
fun WelcomeScreen(
    onGetStarted: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val t = stTokens()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            // Brand mark: concentric secure rings
            val transition = rememberInfiniteTransition(label = "brand")
            val rot by transition.animateFloat(
                initialValue = 0f, targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(4000)),
                label = "rot",
            )
            Canvas(Modifier.size(96.dp)) {
                drawCircle(color = t.emerald.copy(alpha = 0.12f))
                drawCircle(
                    color = t.emerald,
                    radius = this.size.minDimension / 2 - 10.dp.toPx(),
                    style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round),
                )
                drawArc(
                    color = t.lime,
                    startAngle = rot,
                    sweepAngle = 70f,
                    useCenter = false,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
            Spacer(Modifier.height(14.dp))
            Text("واکی‌تاکی", style = MaterialTheme.typography.displaySmall)
            Text(
                "گفتگوی فشاری رمزنگاری‌شده برای تیم‌ها",
                style = MaterialTheme.typography.bodyLarge,
                color = t.greyText,
            )
        }
        Spacer(Modifier.height(28.dp))
        StCard(Modifier.fillMaxWidth(), accent = t.emerald) {
            Text("صدای رمزنگاری‌شده سرتاسری", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Spacer(Modifier.height(6.dp))
            Text(
                "رمزنگاری گروهی با کلید فرستنده و توزیع جفتی کلیدها. " +
                    "بازپخش‌کننده‌ها و میزبان‌ها فقط بسته‌های رمز و نامفهوم جابه‌جا می‌کنند — هرگز نمی‌توانند صدای شما را رمزگشایی کنند.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(12.dp))
        StCard(Modifier.fillMaxWidth(), accent = t.teal) {
            Text("دو حالت اتصال", style = MaterialTheme.typography.labelLarge, color = t.teal)
            Spacer(Modifier.height(6.dp))
            Text(
                "اینترنت: اتصال به سرور واکی‌تاکی. آفلاین: یک گوشی میزبان محلی روی وای‌فای/هات‌اسپات می‌شود و بسته‌های رمز را پخش می‌کند. " +
                    "تعویض حالت همیشه نشست‌های امنیتی را از نو برقرار می‌کند.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(32.dp))
        StButton("شروع کنید", onGetStarted, Modifier.fillMaxWidth())
    }
}

/** Screen 2/3: Permissions — microphone, notifications, foreground service. */
@Composable
fun PermissionsScreen(
    onGranted: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val t = stTokens()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("مجوزها", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(10.dp))
        StCard(accent = t.amber) {
            Text("میکروفون", style = MaterialTheme.typography.labelLarge, color = t.amber)
            Text(
                "ضبط صحبت فشاری (مسیر صوتی VOICE_COMMUNICATION با حذف اکو و حذف نویز).",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(10.dp))
        StCard(accent = t.emerald) {
            Text("اعلان‌ها", style = MaterialTheme.typography.labelLarge, color = t.emerald)
            Text(
                "نشست صحبت و میزبان محلی به‌صورت سرویس پیش‌زمینه اجرا می‌شوند تا مکالمه هنگام پس‌زمینه قطع نشود.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(28.dp))
        RequestPermissions(
            permissions = com.securetalk.core.permissions.StPermissions.requiredList,
            onAllGranted = onGranted,
            onDenied = onGranted, // allow proceeding; PTT will re-request
        )
        StButton("اجازه می‌دهم، ادامه", onGranted, Modifier.fillMaxWidth())
    }
}

/**
 * Screen 3/3: Mode selection — internet vs local.
 *
 * Reached only AFTER a successful login (welcome -> permissions -> login ->
 * device verification -> here), so both branches already have an authenticated
 * session: the offline branch reuses those cached tokens and keeps working with
 * no network at all.
 */
@Composable
fun ModeSelectScreen(
    onPickInternet: () -> Unit,
    onPickLocal: () -> Unit,
    onSkip: () -> Unit,
    viewModel: OnboardingViewModel = hiltViewModel(),
) {
    val t = stTokens()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text("حالت اتصال را انتخاب کنید", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(6.dp))
        Text(
            "ورود شما ثبت شد. حالا مشخص کنید گفتگو از چه مسیری برقرار شود.",
            style = MaterialTheme.typography.bodyMedium,
            color = t.greyText,
        )
        Spacer(Modifier.height(20.dp))
        StCard(Modifier.fillMaxWidth(), accent = t.lime, onClick = {
            viewModel.completeOnboarding()
            onPickInternet()
        }) {
            Text("حالت اینترنت", style = MaterialTheme.typography.labelLarge, color = t.lime)
            Spacer(Modifier.height(6.dp))
            Text(
                "اتصال به سرور واکی‌تاکی از طریق HTTPS/WSS. سرور کف صحبت را هماهنگ می‌کند و صدای رمز را پخش می‌کند.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(12.dp))
        StCard(Modifier.fillMaxWidth(), accent = t.teal, onClick = {
            viewModel.completeOnboarding()
            onPickLocal()
        }) {
            Text("حالت آفلاین", style = MaterialTheme.typography.labelLarge, color = t.teal)
            Spacer(Modifier.height(6.dp))
            Text(
                "همان وای‌فای یا هات‌اسپات. یک گوشی میزبان می‌شود؛ بقیه با NSD یا کد QR آن را می‌یابند. بدون سرور و بدون اینترنت.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        Spacer(Modifier.height(24.dp))
        StButton(
            "بعداً تصمیم می‌گیرم",
            {
                viewModel.completeOnboarding()
                onSkip()
            },
            Modifier.fillMaxWidth(),
            style = StButtonStyle.Ghost,
        )
    }
}
