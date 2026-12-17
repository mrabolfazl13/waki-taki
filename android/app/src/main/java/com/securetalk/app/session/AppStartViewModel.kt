package com.securetalk.app.session

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.securetalk.core.database.data.SettingsRepository
import com.securetalk.core.network.impl.AuthRepository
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
 */
@HiltViewModel
class AppStartViewModel @Inject constructor(
    private val auth: AuthRepository,
    private val settings: SettingsRepository,
) : ViewModel() {

    private val _startDestination = MutableStateFlow<String?>(null)
    val startDestination: StateFlow<String?> = _startDestination.asStateFlow()

    init {
        viewModelScope.launch {
            auth.restoreSession()
            val onboarded = settings.settings.first().onboarded
            _startDestination.value = when {
                auth.session.value.authenticated -> "home"
                onboarded -> "auth/login"
                else -> "onboarding/welcome"
            }
        }
    }
}
