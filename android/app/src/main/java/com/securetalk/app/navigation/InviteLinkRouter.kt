package com.securetalk.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One invitation captured from a deep link or an in-app QR scan.
 *
 * [raw] is the full payload. Local invitations (`securetalk://join?…&h=…&p=…`)
 * must keep their host/port, otherwise they get routed to the ONLINE join flow
 * which calls REST `/invites/validate` and fails with HTTP 401 when there is no
 * internet — the exact bug this type exists to prevent.
 */
data class PendingInvite(
    val raw: String,
    val code: String?,
    val isLocal: Boolean,
)

/**
 * Bridges invitation deep links (https://host/join/CODE, securetalk://join?…) and
 * in-app scans from MainActivity/the scanner to the navigation graph.
 * The invitation is consumed exactly once by the navigation host.
 */
object InviteLinkRouter {
    private val _pending = MutableStateFlow<PendingInvite?>(null)
    val pending: StateFlow<PendingInvite?> = _pending.asStateFlow()

    /** Online (or legacy) invitation that only carries a code. */
    fun onInviteCode(code: String) {
        _pending.value = PendingInvite(raw = code, code = code, isLocal = false)
    }

    /** Full QR/deep-link payload; local ones keep their host/port for offline join. */
    fun onInvite(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        val parsed = com.securetalk.core.network.impl.QrPayload.parse(trimmed)
        _pending.value = PendingInvite(
            raw = trimmed,
            code = parsed?.code ?: extractCode(trimmed),
            isLocal = !parsed?.host.isNullOrBlank() && !parsed?.channelId.isNullOrBlank(),
        )
    }

    fun consume(): PendingInvite? {
        val v = _pending.value
        _pending.value = null
        return v
    }

    private fun extractCode(raw: String): String? = runCatching {
        android.net.Uri.parse(raw).getQueryParameter("c")
    }.getOrNull()
}
