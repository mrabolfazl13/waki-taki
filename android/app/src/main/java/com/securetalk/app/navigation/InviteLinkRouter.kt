package com.securetalk.app.navigation

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Bridges invitation deep links (https://host/join/CODE and
 * securetalk://join?c=CODE) from MainActivity to the navigation graph.
 * The code is consumed exactly once by the navigation host.
 */
object InviteLinkRouter {
    private val _pending = MutableStateFlow<String?>(null)
    val pending: StateFlow<String?> = _pending.asStateFlow()

    fun onInviteCode(code: String) {
        _pending.value = code
    }

    fun consume(): String? {
        val v = _pending.value
        _pending.value = null
        return v
    }
}
