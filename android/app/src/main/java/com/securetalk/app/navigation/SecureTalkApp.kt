package com.securetalk.app.navigation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.securetalk.app.navigation.InviteLinkRouter
import com.securetalk.app.session.AppStartViewModel
import com.securetalk.app.session.SessionController
import com.securetalk.app.service.PttSessionService
import com.securetalk.feature.authentication.DeviceVerificationScreen
import com.securetalk.feature.authentication.LoginScreen
import com.securetalk.feature.authentication.RegisterScreen
import com.securetalk.feature.channel.ActiveChannelScreen
import com.securetalk.feature.channel.ChannelSettingsScreen
import com.securetalk.feature.channels.ChannelInviteScreen
import com.securetalk.feature.channels.CreateChannelScreen
import com.securetalk.feature.channels.JoinChannelScreen
import com.securetalk.feature.devices.DevicesScreen
import com.securetalk.feature.diagnostics.DiagnosticsScreen
import com.securetalk.feature.home.HomeScreen
import com.securetalk.feature.local_network.OfflineHubScreen
import com.securetalk.feature.local_network.HotspotGuideScreen
import com.securetalk.feature.local_network.LocalHostService
import com.securetalk.feature.local_network.LocalJoinScreen
import com.securetalk.feature.members.MembersScreen
import com.securetalk.feature.onboarding.ModeSelectScreen
import com.securetalk.feature.onboarding.PermissionsScreen
import com.securetalk.feature.onboarding.WelcomeScreen
import com.securetalk.feature.security.KeyVerificationScreen
import com.securetalk.feature.security.SecurityOverviewScreen
import com.securetalk.feature.settings.AudioSettingsScreen
import com.securetalk.feature.settings.SettingsScreen

object Routes {
    const val WELCOME = "onboarding/welcome"
    const val PERMISSIONS = "onboarding/permissions"
    const val MODE_SELECT = "onboarding/mode"
    const val LOGIN = "auth/login"
    const val REGISTER = "auth/register"
    const val DEVICE_VERIFY = "auth/device"
    const val HOME = "home"
    const val CREATE_CHANNEL = "channels/create"
    const val JOIN_CHANNEL = "channels/join?code={code}"
    const val CHANNEL_INVITE = "channels/{channelId}/invite"
    const val ACTIVE_CHANNEL = "channel/{channelId}?name={name}"
    const val CHANNEL_SETTINGS = "channel/{channelId}/settings"
    const val MEMBERS = "channel/{channelId}/members"
    const val HOST_SETUP = "local/host"
    const val HOTSPOT_GUIDE = "local/hotspot"
    const val LOCAL_JOIN = "local/join?payload={payload}"

    /** Builds the local-join route; an empty payload just opens the screen. */
    fun localJoin(payload: String = ""): String =
        "local/join?payload=" + android.net.Uri.encode(payload)
    const val SECURITY = "security"
    const val KEY_VERIFY = "security/verify?fp={fp}"
    const val SETTINGS = "settings"
    const val AUDIO_SETTINGS = "settings/audio"
    const val DEVICES = "devices"
    const val DIAGNOSTICS = "diagnostics"
}

/**
 * Navigation covering the full screen set:
 * onboarding(3) auth(3) home(1) channels(3) channel(2) members(1)
 * local_network(3) security(2) settings(2) devices(1) diagnostics(1) = 22 screens.
 */
@Composable
fun SecureTalkApp(
    navController: NavHostController = rememberNavController(),
    startController: SessionController? = null,
) {
    val context = LocalContext.current
    val appStart: AppStartViewModel = hiltViewModel()
    val startDestination by appStart.startDestination.collectAsState()
    // Live authentication flag: the mode-selection screen is unreachable without a
    // session, and the check stays honest if the token is revoked meanwhile.
    val session by appStart.session.collectAsState()
    val authenticated = session.authenticated


    if (startDestination == null) {
        // One /auth/me round-trip: no login screen flash for a persisted session.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    NavHost(
        navController = navController,
        startDestination = startDestination!!,
        enterTransition = {
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220)) +
                androidx.compose.animation.slideInHorizontally(
                    androidx.compose.animation.core.tween(220),
                ) { it / 12 }
        },
        exitTransition = {
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160))
        },
        popEnterTransition = {
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(220))
        },
        popExitTransition = {
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(160)) +
                androidx.compose.animation.slideOutHorizontally(
                    androidx.compose.animation.core.tween(220),
                ) { it / 12 }
        },
    ) {

        // ---- onboarding (3) ------------------------------------------------------------
        composable(Routes.WELCOME) {
            WelcomeScreen(onGetStarted = { navController.navigate(Routes.PERMISSIONS) })
        }
        composable(Routes.PERMISSIONS) {
            // Login comes first: the connection mode (internet/offline) is chosen
            // only after the account is authenticated, so the offline branch still
            // has tokens to work with.
            PermissionsScreen(onGranted = { navController.navigate(Routes.LOGIN) })
        }
        composable(Routes.MODE_SELECT) {
            if (!authenticated) {
                // Mode choice without a session is meaningless; send to login.
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    navController.navigate(Routes.LOGIN) { popUpTo(0) }
                }
            } else {
                ModeSelectScreen(
                    onPickInternet = { navController.navigate(Routes.HOME) { popUpTo(0) } },
                    onPickLocal = { navController.navigate(Routes.HOST_SETUP) },
                    onSkip = { navController.navigate(Routes.HOME) { popUpTo(0) } },
                )
            }
        }

        // ---- authentication (3) ----------------------------------------------------------
        composable(Routes.LOGIN) {
            LoginScreen(
                onSuccess = { navController.navigate(Routes.DEVICE_VERIFY) },
                onGoRegister = { navController.navigate(Routes.REGISTER) },
            )
        }
        composable(Routes.REGISTER) {
            RegisterScreen(
                onSuccess = { navController.navigate(Routes.DEVICE_VERIFY) },
                onGoLogin = { navController.navigate(Routes.LOGIN) },
            )
        }
        composable(Routes.DEVICE_VERIFY) {
            // No mode-select detour: login -> device verification -> the single
            // Connect Hub. Online is the default; "بدون اینترنت؟" on Home leads
            // to the offline host/join flow in one tap.
            DeviceVerificationScreen(
                onDone = {
                    appStart.markOnboarded()
                    navController.navigate(Routes.HOME) { popUpTo(0) }
                },
            )
        }

        // ---- home (1) ---------------------------------------------------------------------
        composable(Routes.HOME) {
            // Deep-linked invitations jump straight into the right flow: local invites
            // (QR with host/port) go offline, plain codes go to the online join screen.
            androidx.compose.runtime.LaunchedEffect(Unit) {
                InviteLinkRouter.pending.collect { invite ->
                    if (invite != null) {
                        InviteLinkRouter.consume()
                        if (invite.isLocal) {
                            navController.navigate(
                                Routes.LOCAL_JOIN.replace(
                                    "{payload}",
                                    android.net.Uri.encode(invite.raw),
                                ),
                            )
                        } else {
                            navController.navigate(
                                Routes.JOIN_CHANNEL.replace(
                                    "{code}",
                                    android.net.Uri.encode(invite.code ?: invite.raw),
                                ),
                            )
                        }
                    }
                }
            }
            HomeScreen(
                onOpenChannel = { id, name ->
                    navController.navigate("channel/$id?name=" + android.net.Uri.encode(name))
                },
                onCreateChannel = { navController.navigate(Routes.CREATE_CHANNEL) },
                onJoinChannel = { navController.navigate(Routes.JOIN_CHANNEL) },
                onGoLocalNetwork = { navController.navigate(Routes.HOST_SETUP) },
                onGoSettings = { navController.navigate(Routes.SETTINGS) },
            )
        }

        // ---- channels (3) -------------------------------------------------------------------
        composable(Routes.CREATE_CHANNEL) {
            CreateChannelScreen(
                onCreated = { id, name ->
                    // Straight into the conversation: the goal is talking, not
                    // staring at an invite screen. QR stays one menu tap away.
                    navController.navigate("channel/$id?name=" + android.net.Uri.encode(name)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.JOIN_CHANNEL,
            arguments = listOf(navArgument("code") { defaultValue = "" }),
        ) { entry ->
            JoinChannelScreen(
                prefillCode = entry.arguments?.getString("code") ?: "",
                onJoined = { id, name ->
                    navController.navigate("channel/$id?name=" + android.net.Uri.encode(name)) {
                        popUpTo(Routes.HOME)
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.CHANNEL_INVITE) { entry ->
            val channelId = entry.arguments?.getString("channelId") ?: ""
            ChannelInviteScreen(
                channelId = channelId,
                onDone = { navController.popBackStack() },
                onBack = { navController.popBackStack() },
            )
        }

        // ---- channel (2) + members (1) --------------------------------------------------------
        composable(
            Routes.ACTIVE_CHANNEL,
            arguments = listOf(
                navArgument("channelId") { defaultValue = "" },
                navArgument("name") { defaultValue = "Channel" },
            ),
        ) { entry ->
            val channelId = entry.arguments?.getString("channelId") ?: ""
            val name = entry.arguments?.getString("name") ?: "Channel"
            ActiveChannelScreen(
                channelId = channelId,
                channelName = name,
                onLeave = {
                    PttSessionService.stop(context)
                    appStart.resetToOnlineRouting()
                    navController.navigate(Routes.HOME) { popUpTo(Routes.HOME) }
                },
                onOpenSettings = { id ->
                    navController.navigate(Routes.CHANNEL_SETTINGS.replace("{channelId}", id))
                },
                onStartPttService = { runCatching { PttSessionService.start(context) } },
                onStopPttService = { runCatching { PttSessionService.stop(context) } },
            )
        }
        composable(Routes.CHANNEL_SETTINGS) { entry ->
            val channelId = entry.arguments?.getString("channelId") ?: ""
            ChannelSettingsScreen(
                channelId = channelId,
                onInvite = { id ->
                    navController.navigate(Routes.CHANNEL_INVITE.replace("{channelId}", id))
                },
                onBack = { navController.popBackStack() },
            )
        }
        composable(Routes.MEMBERS) { entry ->
            val channelId = entry.arguments?.getString("channelId") ?: ""
            MembersScreen(
                channelId = channelId,
                onInvite = { id ->
                    navController.navigate(Routes.CHANNEL_INVITE.replace("{channelId}", id))
                },
                onBack = { navController.popBackStack() },
            )
        }

        // ---- local network (3) ------------------------------------------------------------------
        composable(Routes.HOST_SETUP) {
            if (!authenticated) {
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    navController.navigate(Routes.LOGIN) { popUpTo(0) }
                }
            } else {
                OfflineHubScreen(
                    initialPayload = "",
                    onBack = { navController.popBackStack() },
                    onStartService = { LocalHostService.start(context) },
                    onStopService = { LocalHostService.stop(context) },
                    onEnterChannel = { id, name ->
                        navController.navigate(
                            Routes.ACTIVE_CHANNEL
                                .replace("{channelId}", id)
                                .replace("{name}", android.net.Uri.encode(name)),
                        )
                    },
                )
            }
        }
        composable(Routes.HOTSPOT_GUIDE) {
            HotspotGuideScreen(onBack = { navController.popBackStack() })
        }
        composable(
            Routes.LOCAL_JOIN,
            arguments = listOf(navArgument("payload") { defaultValue = "" }),
        ) { entry ->
            if (!authenticated) {
                androidx.compose.runtime.LaunchedEffect(Unit) {
                    navController.navigate(Routes.LOGIN) { popUpTo(0) }
                }
            } else {
                OfflineHubScreen(
                    initialPayload = entry.arguments?.getString("payload").orEmpty(),
                    onBack = { navController.popBackStack() },
                    onStartService = { LocalHostService.start(context) },
                    onStopService = { LocalHostService.stop(context) },
                    onEnterChannel = { id, name ->
                        navController.navigate(
                            Routes.ACTIVE_CHANNEL
                                .replace("{channelId}", id)
                                .replace("{name}", android.net.Uri.encode(name)),
                        )
                    },
                )
            }
        }

        // ---- security (2) -------------------------------------------------------------------------
        composable(Routes.SECURITY) {
            SecurityOverviewScreen(
                onVerifyKeys = { navController.navigate("security/verify?fp=") },
                onBack = { navController.popBackStack() },
            )
        }
        composable(
            Routes.KEY_VERIFY,
            arguments = listOf(navArgument("fp") { defaultValue = "" }),
        ) { entry ->
            KeyVerificationScreen(
                remoteFingerprint = entry.arguments?.getString("fp") ?: "",
                onBack = { navController.popBackStack() },
            )
        }

        // ---- settings (2) -----------------------------------------------------------------------------
        composable(Routes.SETTINGS) {
            SettingsScreen(
                onLogout = { navController.navigate(Routes.LOGIN) { popUpTo(0) } },
                onGoDevices = { navController.navigate(Routes.DEVICES) },
                onGoDiagnostics = { navController.navigate(Routes.DIAGNOSTICS) },
                onGoSecurity = { navController.navigate(Routes.SECURITY) },
                onBack = { navController.popBackStack() },
                onStopPttService = { PttSessionService.stop(context) },
            )
        }
        composable(Routes.AUDIO_SETTINGS) {
            AudioSettingsScreen(onBack = { navController.popBackStack() })
        }

        // ---- devices (1) + diagnostics (1) ---------------------------------------------------------------
        composable(Routes.DEVICES) { DevicesScreen(onBack = { navController.popBackStack() }) }
        composable(Routes.DIAGNOSTICS) { DiagnosticsScreen(onBack = { navController.popBackStack() }) }
    }
}
