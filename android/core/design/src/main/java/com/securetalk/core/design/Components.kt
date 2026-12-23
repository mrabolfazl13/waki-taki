package com.securetalk.core.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.Canvas

// ============================================================================
// WakiTaki component library — every control reads tokens from the theme
// (LocalStExtended / Material scheme). No hardcoded colors outside Theme.kt.
// ============================================================================

/** Shortcut to the current extended tokens. */
@Composable
fun stTokens(): StExtended = LocalStExtended.current

/**
 * Standard full-screen scaffold.
 *
 * The app runs edge-to-edge, so WITHOUT this wrapper every screen drew under the
 * status bar, the gesture navigation bar and the keyboard — the PTT control and
 * the bottom action rows were literally unreachable. Every screen composes its
 * content inside [StScreen].
 */
@Composable
fun StScreen(
    modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxSize()
            .systemBarsPadding()
            .imePadding(),
        content = content,
    )
}

// ---------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------

enum class StButtonStyle { Primary, Ghost, Danger }

/** Custom button: filled emerald (Primary), ghost outline, or danger fill. */
@Composable
fun StButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: StButtonStyle = StButtonStyle.Primary,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val t = stTokens()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.97f else 1f, tween(StMotion.FastMs), label = "btnScale")
    val bg = when {
        !enabled -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
        style == StButtonStyle.Primary -> MaterialTheme.colorScheme.primary
        style == StButtonStyle.Danger -> StColors.TxRed
        else -> Color.Transparent
    }
    val fg = when {
        !enabled -> t.greyText
        style == StButtonStyle.Primary -> MaterialTheme.colorScheme.onPrimary
        style == StButtonStyle.Danger -> Color.White
        else -> MaterialTheme.colorScheme.primary
    }
    val shape = MaterialTheme.shapes.small
    Box(
        modifier = modifier
            .scale(scale)
            .clip(shape)
            .background(bg)
            .then(
                if (style == StButtonStyle.Ghost) {
                    Modifier.border(1.dp, if (enabled) t.border else Color.Transparent, shape)
                } else Modifier
            )
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .defaultMinSize(minHeight = StMinTouchTarget)
            .padding(horizontal = if (compact) 16.dp else 20.dp, vertical = if (compact) 10.dp else 13.dp)
            .semantics { role = Role.Button },
        contentAlignment = Alignment.Center,
    ) {
        // No .uppercase(): the UI is Persian, where letter case is meaningless and
        // a text transform only mangles mixed Persian/Latin labels.
        Text(
            label,
            style = MaterialTheme.typography.labelLarge,
            color = fg,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Square icon button used in headers and list rows. Always exposes a
 * `contentDescription` so screen readers can announce it.
 */
@Composable
fun StIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tint: Color? = null,
    enabled: Boolean = true,
) {
    val t = stTokens()
    IconButton(
        onClick = onClick,
        modifier = modifier.size(StMinTouchTarget),
        enabled = enabled,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = tint ?: if (enabled) MaterialTheme.colorScheme.primary else t.greyText,
            modifier = Modifier.size(22.dp),
        )
    }
}

/** Full-width convenience wrapper. */
@Composable
fun StButtonFull(label: String, onClick: () -> Unit, style: StButtonStyle = StButtonStyle.Primary, enabled: Boolean = true) =
    StButton(label, onClick, Modifier.fillMaxWidth(), style = style, enabled = enabled)

// ---------------------------------------------------------------------------
// Cards / panels
// ---------------------------------------------------------------------------

/** Custom card panel with layered border, optional accent edge. */
@Composable
fun StCard(
    modifier: Modifier = Modifier,
    accent: Color? = null,
    onClick: (() -> Unit)? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
    val t = stTokens()
    val shape = MaterialTheme.shapes.medium
    val base = Modifier
        .clip(shape)
        .background(MaterialTheme.colorScheme.surface)
        .border(1.dp, t.border, shape)
    Box(
        modifier = (if (onClick != null) base.clickable(onClick = onClick) else base).then(modifier),
    ) {
        Row(Modifier.height(androidx.compose.foundation.layout.IntrinsicSize.Min)) {
            if (accent != null) {
                Box(
                    Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .background(accent),
                )
            }
            Column(Modifier.padding(16.dp).weight(1f), content = content)
        }
    }
}

// ---------------------------------------------------------------------------
// Text fields
// ---------------------------------------------------------------------------

/**
 * Styled text input with token-driven colors and focus accent.
 *
 * Supports masked input ([isPassword]) with a built-in show/hide toggle, the
 * correct keyboard type for the field's purpose, a visible error message, and
 * an IME action so the keyboard's enter key does the expected thing instead of
 * silently doing nothing.
 */
@Composable
fun StTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    isPassword: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onImeAction: (() -> Unit)? = null,
    error: String? = null,
    enabled: Boolean = true,
    supportingText: String? = null,
) {
    val t = stTokens()
    // Revealed state survives rotation so the user does not lose their place.
    var revealed by rememberSaveable { mutableStateOf(false) }
    val transformation: VisualTransformation =
        if (isPassword && !revealed) PasswordVisualTransformation() else VisualTransformation.None

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, style = MaterialTheme.typography.labelMedium) },
        placeholder = placeholder?.let { { Text(it, style = MaterialTheme.typography.bodyMedium) } },
        modifier = modifier.fillMaxWidth(),
        singleLine = singleLine,
        enabled = enabled,
        isError = error != null,
        shape = MaterialTheme.shapes.small,
        visualTransformation = transformation,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction),
        keyboardActions = androidx.compose.foundation.text.KeyboardActions(
            onDone = { onImeAction?.invoke() },
            onGo = { onImeAction?.invoke() },
            onNext = { onImeAction?.invoke() },
            onSend = { onImeAction?.invoke() },
        ),
        trailingIcon = if (isPassword) {
            {
                StIconButton(
                    icon = if (revealed) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                    contentDescription = if (revealed) "پنهان کردن رمز" else "نمایش رمز",
                    onClick = { revealed = !revealed },
                    tint = t.greyText,
                )
            }
        } else null,
        supportingText = when {
            error != null -> { { Text(error, style = MaterialTheme.typography.labelMedium, color = t.txRed) } }
            supportingText != null -> { { Text(supportingText, style = MaterialTheme.typography.labelMedium, color = t.greyText) } }
            else -> null
        },
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = MaterialTheme.colorScheme.primary,
            unfocusedBorderColor = t.border,
            focusedLabelColor = MaterialTheme.colorScheme.primary,
            cursorColor = MaterialTheme.colorScheme.primary,
            errorBorderColor = t.txRed,
            errorLabelColor = t.txRed,
        ),
    )
}

// ---------------------------------------------------------------------------
// Status indicators / avatars / chips
// ---------------------------------------------------------------------------

/** Connection-quality pill used in headers (status LED + label). */
@Composable
fun ConnectionBadge(
    state: String,
    connected: Boolean,
    degraded: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val t = stTokens()
    val ledColor = when {
        degraded -> t.amber
        connected -> t.emerald
        else -> t.txRed
    }
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, t.border, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        StPulsingDot(color = ledColor, animate = degraded)
        Text(
            state,
            style = MaterialTheme.typography.labelSmall,
            color = if (connected) t.emerald else t.greyText,
        )
    }
}

/** Small dot with optional soft pulse (used for degraded/reconnecting states). */
@Composable
fun StPulsingDot(color: Color, animate: Boolean = false, size: Dp = 8.dp) {
    if (!animate) {
        Box(Modifier.size(size).clip(CircleShape).background(color))
        return
    }
    val transition = rememberInfiniteTransition(label = "pulse")
    val alpha by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(StMotion.SlowMs), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Box(Modifier.size(size).clip(CircleShape).background(color.copy(alpha = alpha)))
}

/** Circle avatar with deterministic member color and initial(s). */
@Composable
fun StAvatar(name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, speaking: Boolean = false) {
    val t = stTokens()
    val palette = listOf(t.emerald, t.lime, t.teal, t.amber, Color(0xFF7C9EFF), Color(0xFFE38BD0))
    val hue = remember(name) { name.hashCode().let { if (it == Int.MIN_VALUE) 0 else it } .let { kotlin.math.abs(it) % palette.size } }
    val color = palette[hue]
    val scale by animateFloatAsState(if (speaking) 1.12f else 1f, tween(StMotion.FastMs), label = "avatarScale")
    Box(
        modifier = modifier
            .size(size)
            .scale(scale)
            .clip(CircleShape)
            .background(color.copy(alpha = 0.22f))
            .border(if (speaking) 2.dp else 1.dp, if (speaking) color else t.border, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            name.trim().take(2).ifBlank { "?" },
            style = MaterialTheme.typography.labelMedium,
            color = color,
        )
    }
}

/** Monospace chip for meta info (member count, epoch, codec…). */
@Composable
fun StChip(text: String, modifier: Modifier = Modifier, accent: Color? = null) {
    val t = stTokens()
    Row(
        modifier = modifier
            .clip(MaterialTheme.shapes.extraSmall)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, t.border, MaterialTheme.shapes.extraSmall)
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        accent?.let { Box(Modifier.size(6.dp).clip(CircleShape).background(it)) }
        // No .uppercase(): meaningless on Persian and shouty on Latin.
        Text(text, style = MaterialTheme.typography.labelSmall, color = t.greyText)
    }
}

// ---------------------------------------------------------------------------
// Switch / slider
// ---------------------------------------------------------------------------

@Composable
fun StSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    Switch(
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        colors = SwitchDefaults.colors(
            checkedTrackColor = MaterialTheme.colorScheme.primary,
            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
            uncheckedTrackColor = MaterialTheme.colorScheme.surfaceVariant,
            uncheckedThumbColor = stTokens().greyText,
            uncheckedBorderColor = stTokens().border,
        ),
    )
}

// ---------------------------------------------------------------------------
// Waveform (live audio activity)
// ---------------------------------------------------------------------------

/**
 * Lightweight waveform: N bars driven by [level] (0..1). Animates ONLY while
 * [active]; the old version span an infinite transition unconditionally, which
 * kept rendering frames forever even on a fully idle screen.
 */
@Composable
fun StWaveform(
    level: Float,
    active: Boolean,
    modifier: Modifier = Modifier,
    barCount: Int = 24,
    color: Color? = null,
) {
    val t = stTokens()
    val barColor = color ?: t.emerald
    val lv = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)
    // Conditional transition: no idle screen should pay for an animation.
    val phase: Float = if (active) {
        val transition = rememberInfiniteTransition(label = "wave")
        transition.animateFloat(
            initialValue = 0f, targetValue = (2 * Math.PI).toFloat(),
            animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing)),
            label = "phase",
        ).value
    } else {
        0f
    }
    Canvas(modifier = modifier.height(40.dp)) {
        val w = size.width / barCount
        val mid = size.height / 2
        for (i in 0 until barCount) {
            val p = i / barCount.toFloat()
            val wave = if (active) {
                val a = (Math.sin((phase + p * 6.0)).toFloat() + 1f) / 2f
                0.15f + a * 0.85f * (0.35f + lv * 0.65f)
            } else {
                0.12f
            }
            val h = size.height * wave.coerceIn(0.08f, 1f)
            drawRoundRect(
                color = barColor.copy(alpha = if (active) 0.95f else 0.35f),
                topLeft = androidx.compose.ui.geometry.Offset(i * w + w * 0.2f, mid - h / 2),
                size = androidx.compose.ui.geometry.Size(w * 0.45f, h),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.2f),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Loading / empty / error states
// ---------------------------------------------------------------------------

/** Shimmering skeleton block. */
@Composable
fun StSkeleton(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton")
    val alpha by transition.animateFloat(
        initialValue = 0.35f, targetValue = 0.8f,
        animationSpec = infiniteRepeatable(tween(StMotion.SlowMs), RepeatMode.Reverse),
        label = "shimmer",
    )
    Box(
        modifier
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = alpha)),
    )
}

/** Custom state block: loading spinner, empty or error layout + optional action. */
@Composable
fun StateBlock(
    title: String,
    detail: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    loading: Boolean = false,
) {
    val t = stTokens()
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            val transition = rememberInfiniteTransition(label = "loader")
            val rot by transition.animateFloat(
                initialValue = 0f, targetValue = 360f,
                animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
                label = "rot",
            )
            Canvas(Modifier.size(34.dp)) {
                drawArc(
                    color = t.emerald,
                    startAngle = rot,
                    sweepAngle = 100f,
                    useCenter = false,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round),
                )
            }
        }
        Spacer(Modifier.height(if (loading) 12.dp else 0.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
        detail?.let {
            Spacer(Modifier.height(6.dp))
            Text(it, style = MaterialTheme.typography.bodyMedium, color = t.greyText, textAlign = TextAlign.Center)
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(16.dp))
            StButton(actionLabel, onAction, compact = true)
        }
    }
}

// ---------------------------------------------------------------------------
// Banners
// ---------------------------------------------------------------------------

@Composable
fun OfflineBanner(visible: Boolean, text: String = "اتصال قطع است — ارسال صدا ممکن نیست") {
    androidx.compose.animation.AnimatedVisibility(visible) {
        val t = stTokens()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(t.txRed.copy(alpha = 0.14f))
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.Center,
        ) {
            Text(text, style = MaterialTheme.typography.labelSmall, color = t.txRed)
        }
    }
}

// ---------------------------------------------------------------------------
// Push To Talk (Command Center primary control)
// ---------------------------------------------------------------------------

/**
 * The PTT control: large circular button with animated state rings, waveform
 * and live label. States: idle / listening (queue) / transmitting / connecting
 * / error. Canvas rings — no blurs, low CPU, safe on weak devices.
 */
@Composable
fun PttButton(
    isSpeaking: Boolean,
    isQueueing: Boolean,
    queuePosition: Int?,
    connecting: Boolean,
    error: Boolean,
    enabled: Boolean,
    onPttDown: () -> Unit,
    onPttUp: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 148.dp,
) {
    val t = stTokens()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val haptics = LocalHapticFeedback.current
    val accent = when {
        error -> t.txRed
        isSpeaking -> t.txRed
        isQueueing -> t.amber
        connecting -> t.teal
        else -> t.lime
    }
    val targetScale = when {
        pressed && enabled -> 0.94f
        else -> 1f
    }
    val scale by animateFloatAsState(targetScale, tween(StMotion.FastMs), label = "pttScale")

    // Halo rings exist ONLY in the busy states; an unconditional infinite
    // transition used to render frames forever even while idle.
    val ringAlpha: Float
    val ringRadius: Float
    if (isSpeaking || isQueueing || connecting) {
        val ringTransition = rememberInfiniteTransition(label = "ring")
        ringAlpha = ringTransition.animateFloat(
            initialValue = 0.7f, targetValue = 0f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
            label = "ringAlpha",
        ).value
        ringRadius = ringTransition.animateFloat(
            initialValue = 0.55f, targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1200, easing = LinearEasing)),
            label = "ringRadius",
        ).value
    } else {
        ringAlpha = 0f
        ringRadius = 0.55f
    }

    val stateLabel = when {
        error -> "خطا در ارسال"
        isSpeaking -> "در حال ارسال صدا"
        isQueueing -> "در صف صحبت"
        connecting -> "در حال اتصال"
        enabled -> "آماده — نگه دارید"
        else -> "برای ارسال متصل شوید"
    }
    val innerLabel = when {
        error -> "خطا"
        isSpeaking -> "پخش زنده"
        isQueueing -> "صف ${(queuePosition ?: 0).faNum()}"
        connecting -> "اتصال"
        enabled -> "صحبت"
        else -> "آفلاین"
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(contentAlignment = Alignment.Center) {
            // Animated halo rings while transmitting / queued / connecting
            if (isSpeaking || isQueueing || connecting) {
                Canvas(Modifier.size(size * 1.55f)) {
                    drawCircle(
                        color = accent.copy(alpha = ringAlpha * 0.55f),
                        radius = this.size.minDimension / 2 * ringRadius,
                        style = Stroke(width = 3.dp.toPx()),
                    )
                }
            }
            Canvas(Modifier.size(size)) {
                drawCircle(color = accent.copy(alpha = 0.10f))
                drawCircle(
                    color = accent,
                    radius = this.size.minDimension / 2 - 2.dp.toPx(),
                    style = Stroke(width = if (isSpeaking || pressed) 4.dp.toPx() else 2.5.dp.toPx()),
                )
            }
            Box(
                modifier = Modifier
                    .size(size * 0.8f)
                    .scale(scale)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .border(1.dp, t.border, CircleShape)
                    .clickable(
                        interactionSource = interaction,
                        indication = null,
                        enabled = enabled,
                        onClick = { /* press semantics handled below */ },
                    )
                    // TalkBack: it IS a button, its state is announced, and the
                    // long-click emulates hold-to-talk for non-touch use.
                    .semantics {
                        role = Role.Button
                        contentDescription = "دکمهٔ صحبت"
                        stateDescription = stateLabel
                        onLongClick {
                            if (enabled) {
                                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                onPttDown()
                            }
                            true // handled
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    StWaveform(
                        level = if (isSpeaking) 0.9f else if (isQueueing) 0.4f else 0.1f,
                        active = isSpeaking || isQueueing,
                        barCount = 10,
                        color = accent,
                        modifier = Modifier.width(size * 0.55f),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = innerLabel,
                        style = MaterialTheme.typography.labelLarge,
                        color = if (enabled || error) accent else t.greyText,
                    )
                }
            }
            // Press/release layer covering the whole control
            Box(
                Modifier
                    .size(size * 1.55f)
                    .pointerInput(enabled) {
                        if (!enabled) return@pointerInput
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onPttDown()
                            waitForUpOrCancellation()
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            onPttUp()
                        }
                    },
            )
        }
        Spacer(Modifier.height(10.dp))
        Text(
            text = stateLabel,
            style = MaterialTheme.typography.labelSmall,
            color = t.greyText,
            textAlign = TextAlign.Center,
        )
    }
}

/** Legacy bar-style PTT (kept for compatibility with smaller layouts). */
@Composable
fun PttBar(
    isSpeaking: Boolean,
    isQueueing: Boolean,
    queuePosition: Int?,
    enabled: Boolean,
    onPttDown: () -> Unit,
    onPttUp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val t = stTokens()
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        PttButton(
            isSpeaking = isSpeaking,
            isQueueing = isQueueing,
            queuePosition = queuePosition,
            connecting = false,
            error = false,
            enabled = enabled,
            onPttDown = onPttDown,
            onPttUp = onPttUp,
        )
    }
}

// ---------------------------------------------------------------------------
// Top bar / section headers
// ---------------------------------------------------------------------------

/** Custom top bar: title + optional trailing content, no default elevation. */
@Composable
fun StTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    trailing: @Composable (() -> Unit)? = null,
) {
    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (onBack != null) {
            // AutoMirrored ArrowBack flips itself in RTL; the old Text("‹")
            // pointed the wrong way and had no label for TalkBack.
            StIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "بازگشت",
                onClick = onBack,
            )
        }
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        trailing?.invoke()
    }
}

/** Section label with accent tick (Persian text is never upper-cased). */
@Composable
fun StSectionLabel(text: String, modifier: Modifier = Modifier) {
    val t = stTokens()
    Row(modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(4.dp, 14.dp).clip(RoundedCornerShape(2.dp)).background(MaterialTheme.colorScheme.primary))
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, color = t.greyText)
    }
}
