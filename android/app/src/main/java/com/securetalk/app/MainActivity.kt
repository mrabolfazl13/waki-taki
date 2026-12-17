package com.securetalk.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.fillMaxSize
import com.securetalk.app.navigation.InviteLinkRouter
import com.securetalk.app.navigation.SecureTalkApp
import com.securetalk.app.session.SessionController
import com.securetalk.core.design.SecureTalkTheme
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var sessionController: SessionController

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        sessionController.start()
        handleInviteIntent()
        setContent {
            SecureTalkTheme {
                // Persian-first UI: full right-to-left layout for every screen.
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.ui.platform.LocalLayoutDirection provides
                        androidx.compose.ui.unit.LayoutDirection.Rtl,
                ) {
                    // Wrap the app root in Surface so LocalContentColor resolves to
                    // onBackground (otherwise raw Text composable defaults to black).
                    androidx.compose.material3.Surface(
                        modifier = androidx.compose.ui.Modifier.fillMaxSize(),
                        color = androidx.compose.material3.MaterialTheme.colorScheme.background,
                        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onBackground,
                    ) {
                        SecureTalkApp()
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleInviteIntent(intent)
    }

    /**
     * Extracts the invitation from https://…/join/CODE or securetalk://join?…
     *
     * The FULL payload is forwarded, not just the code: a local (offline) invite
     * carries `h`/`p`/`ch`, and dropping them routes the user into the online join
     * flow, which calls REST and returns HTTP 401 with no internet.
     */
    private fun handleInviteIntent(intent: android.content.Intent = getIntent()) {
        val data = intent.data ?: return
        val raw = data.toString()
        val code: String? = when {
            data.host == "join" && data.scheme == "securetalk" ->
                data.getQueryParameter("c")
            data.pathSegments.firstOrNull() == "join" ->
                data.pathSegments.getOrNull(1)
            else -> null
        }
        if (!code.isNullOrBlank()) {
            // Local invites keep host/port so the offline screen can join directly.
            if (data.scheme == "securetalk" && !data.getQueryParameter("h").isNullOrBlank()) {
                InviteLinkRouter.onInvite(raw)
            } else {
                InviteLinkRouter.onInviteCode(code.trim())
            }
        }
    }
}
