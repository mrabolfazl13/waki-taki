package com.securetalk.app.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.database.data.SettingsRepository
import com.securetalk.core.network.impl.AuthRepository
import com.securetalk.core.network.impl.SessionInfo
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Decides the first screen once, before the NavHost is composed.
 *
 * Tokens alone survive a restart; the in-memory session does not. Verifying the
 * stored token with /auth/me restores the identity so an already registered
 * device goes straight to Home instead of being asked for the invite code again.
 *
 * Order of the flow is fixed: welcome -> permissions -> LOGIN -> device
 * verification -> mode selection. Login always precedes the choice between the
 * internet and offline links.
 */
@HiltViewModel
class AppStartViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val settings: SettingsRepository,
    private val modeHolder: com.securetalk.app.di.ModeHolder,
) : ViewModel() {

    private val _startDestination = MutableStateFlow<String?>(null)
    val startDestination: StateFlow<String?> = _startDestination.asStateFlow()

    /** Live session, so screens can verify authentication without a round-trip. */
    val session: StateFlow<SessionInfo> = auth.session

    /** Returning to Home from a local channel restores online routing for Home actions. */
    fun resetToOnlineRouting() {
        modeHolder.useLocal = false
    }

    /** Called after fresh login so a restart goes straight to Home. */
    fun markOnboarded() {
        viewModelScope.launch { settings.setOnboarded(true) }
    }

    init {
        viewModelScope.launch {
            auth.restoreSession()
            val authenticated = auth.session.value.authenticated
            // The connection mode (online / offline) is no longer a blocking
            // onboarding screen: it lives on the Home connect hub, where "بدون
            // اینترنت؟" is always one tap away. An authenticated session therefore
            // always lands straight on Home, skipping the old mode-select detour.
            if (authenticated) settings.setOnboarded(true)
            _startDestination.value = when {
                authenticated -> "home"
                settings.settings.first().onboarded -> "auth/login"
                else -> "onboarding/welcome"
            }
        }
    }
}
