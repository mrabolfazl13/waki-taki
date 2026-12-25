package com.securetalk.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTouchHeightIsEqualTo
import androidx.compose.ui.test.assertTouchWidthIsEqualTo
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import com.securetalk.app.navigation.Routes
import com.securetalk.app.navigation.backToHome
import com.securetalk.core.common.model.ConnectionState
import com.securetalk.core.database.data.SettingsRepository
import com.securetalk.core.design.SecureTalkTheme
import com.securetalk.core.design.StButton
import com.securetalk.core.design.StIconButton
import com.securetalk.core.design.StTopBar
import com.securetalk.core.network.localhost.LocalHostServer
import com.securetalk.feature.channel.PendingLocalJoinsCard
import com.securetalk.feature.settings.AudioSettingsContent
import com.securetalk.feature.settings.SettingsContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * T4-3: Compose UI tests (Robolectric, createComposeRule) covering:
 *  - back button on secondary screens returns to HOME in one click (also when
 *    the secondary screen is a cold-start/deep-link root);
 *  - Settings shows Persian audio route names and never raw `connection ·`;
 *  - in-channel host approval banner shows «تأیید ورود» and hides after approval;
 *  - back button exposes a contentDescription and a 48dp touch target.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class Phase4UiTest {

    @get:Rule
    val rule = createComposeRule()

    private fun sampleSettings() = SettingsRepository.Settings(
        displayName = "کاربر آزمایشی",
        apiBaseUrl = "https://example.test/",
        defaultSpeaker = true,
        diagnosticsEnabled = true,
    )

    @Composable
    private fun SettingsRoute(onBack: () -> Unit) {
        SettingsContent(
            settings = sampleSettings(),
            displayName = "کاربر آزمایشی",
            connection = ConnectionState.ONLINE_CONNECTED,
            saving = false,
            savedMessage = null,
            onSetDisplayName = {},
            onSetApiBaseUrl = {},
            onSetDefaultSpeaker = {},
            onSetDiagnostics = {},
            onLogoutConfirmed = {},
            onBack = onBack,
        )
    }

    @Test
    fun back_button_from_secondary_screen_navigates_to_home_in_one_click() {
        rule.setContent {
            SecureTalkTheme {
                val nav = rememberNavController()
                LaunchedEffect(Unit) {
                    if (nav.currentDestination?.route == Routes.HOME) nav.navigate(Routes.SETTINGS)
                }
                NavHost(
                    navController = nav,
                    startDestination = Routes.HOME,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable(Routes.HOME) { Text("HOME_ROOT") }
                    composable(Routes.SETTINGS) { SettingsRoute(onBack = { nav.backToHome() }) }
                }
            }
        }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("تنظیمات").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("بازگشت").assertExists().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("HOME_ROOT").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("HOME_ROOT").assertExists()
        rule.onNodeWithText("تنظیمات").assertDoesNotExist()
    }

    @Test
    fun back_button_from_nested_secondary_screen_returns_to_home_in_one_click() {
        rule.setContent {
            SecureTalkTheme {
                val nav = rememberNavController()
                LaunchedEffect(Unit) {
                    if (nav.currentDestination?.route == Routes.HOME) {
                        nav.navigate(Routes.SETTINGS)
                        nav.navigate(Routes.DEVICES)
                    }
                }
                NavHost(
                    navController = nav,
                    startDestination = Routes.HOME,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable(Routes.HOME) { Text("HOME_ROOT") }
                    composable(Routes.SETTINGS) { SettingsRoute(onBack = { nav.backToHome() }) }
                    composable(Routes.DEVICES) {
                        Column {
                            StTopBar(title = "دستگاه‌ها", onBack = { nav.backToHome() })
                            Text("DEVICES_BODY")
                        }
                    }
                }
            }
        }
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("DEVICES_BODY").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithContentDescription("بازگشت").assertExists().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("HOME_ROOT").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("HOME_ROOT").assertExists()
        rule.onNodeWithText("DEVICES_BODY").assertDoesNotExist()
    }

    @Test
    fun back_button_from_cold_start_secondary_screen_still_lands_on_home() {
        rule.setContent {
            SecureTalkTheme {
                val nav = rememberNavController()
                NavHost(
                    navController = nav,
                    startDestination = Routes.SETTINGS,
                    enterTransition = { EnterTransition.None },
                    exitTransition = { ExitTransition.None },
                    popEnterTransition = { EnterTransition.None },
                    popExitTransition = { ExitTransition.None },
                ) {
                    composable(Routes.HOME) { Text("HOME_ROOT") }
                    composable(Routes.SETTINGS) { SettingsRoute(onBack = { nav.backToHome() }) }
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("بازگشت").assertExists().performClick()
        rule.waitUntil(5_000) {
            rule.onAllNodesWithText("HOME_ROOT").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("HOME_ROOT").assertExists()
    }

    @Test
    fun settings_shows_persian_audio_routes_and_no_raw_connection_text() {
        rule.setContent {
            SecureTalkTheme { SettingsRoute(onBack = {}) }
        }
        rule.waitForIdle()

        // Every supported route is listed in Persian (single source of truth Labels.kt).
        listOf("بلندگو", "گوشی", "هدفون سیمی", "بلوتوث").forEach { label ->
            rule.onNodeWithText(label).assertExists()
        }
        rule.onNodeWithText("مسیرهای صوتی").assertExists()

        // The old audit finding: raw `connection · online` leaked into Settings.
        assertEquals(
            0,
            rule.onAllNodesWithText("connection", substring = true, ignoreCase = true)
                .fetchSemanticsNodes().size,
        )
        rule.onNodeWithText("وضعیت اتصال:", substring = true).assertExists()
    }

    @Test
    fun audio_settings_screen_lists_persian_routes_too() {
        rule.setContent {
            SecureTalkTheme {
                AudioSettingsContent(
                    settings = sampleSettings(),
                    onSetDefaultSpeaker = {},
                    onBack = {},
                )
            }
        }
        rule.waitForIdle()
        listOf("بلندگو", "گوشی", "هدفون سیمی", "بلوتوث").forEach { label ->
            rule.onNodeWithText(label).assertExists()
        }
    }

    @Test
    fun pending_local_join_shows_approve_button_and_hides_after_approval() {
        val pending = mutableStateListOf(
            LocalHostServer.PendingJoin(
                requestId = "req-1",
                deviceId = "guest-device-1",
                displayName = "مهمان آزمایشی",
                channelId = "channel-1",
                channelName = "گروه آزمایشی",
            ),
        )
        rule.setContent {
            SecureTalkTheme {
                Column {
                    PendingLocalJoinsCard(
                        pending = pending,
                        onApprove = { id -> pending.removeAll { it.requestId == id } },
                        onApproveAll = { pending.clear() },
                    )
                }
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("درخواست ورود به گروه").assertExists()
        rule.onNodeWithText("مهمان آزمایشی").assertExists()
        rule.onNodeWithText("تأیید ورود").assertExists().performClick()
        rule.waitForIdle()

        rule.onNodeWithText("تأیید ورود").assertDoesNotExist()
        rule.onNodeWithText("درخواست ورود به گروه").assertDoesNotExist()
        assertEquals(0, pending.size)
    }

    @Test
    fun back_button_has_content_description_and_48dp_touch_target() {
        rule.setContent {
            SecureTalkTheme { StTopBar(title = "تنظیمات", onBack = {}) }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("بازگشت")
            .assertExists()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
    }

    @Test
    fun clickable_header_icons_have_content_descriptions_and_48dp_targets() {
        var clicked = ""
        rule.setContent {
            SecureTalkTheme {
                Row {
                    StIconButton(Icons.Filled.Settings, "تنظیمات", { clicked = "settings" })
                    StIconButton(Icons.Filled.MoreVert, "گزینه‌های کانال", { clicked = "more" })
                }
            }
        }
        rule.waitForIdle()
        rule.onNodeWithContentDescription("تنظیمات")
            .assertExists()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
            .performClick()
        assertEquals("settings", clicked)
        rule.onNodeWithContentDescription("گزینه‌های کانال")
            .assertExists()
            .assertTouchWidthIsEqualTo(48.dp)
            .assertTouchHeightIsEqualTo(48.dp)
            .performClick()
        assertEquals("more", clicked)
    }

    @Test
    fun long_button_label_stays_inside_48dp_button_at_1_3x_font_scale() {
        val label = "لغو همه و خروج از حساب کاربری"
        rule.setContent {
            SecureTalkTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, fontScale = 1.3f),
                ) {
                    Box(Modifier.width(320.dp).padding(16.dp)) {
                        StButton(label, {}, Modifier.width(280.dp))
                    }
                }
            }
        }
        rule.waitForIdle()
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(label, useUnmergedTree = true)
            .assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("no text layout produced", layouts.isNotEmpty())
        assertEquals(1.3f, layouts.first().layoutInput.density.fontScale, 0.001f)
        val buttonBounds = rule.onNodeWithText(label).getUnclippedBoundsInRoot()
        val textBounds = rule.onNodeWithText(label, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val buttonHeight = buttonBounds.bottom - buttonBounds.top
        assertTrue("button shorter than 48dp: $buttonHeight", buttonHeight >= 48.dp)
        assertTrue(
            "text $textBounds is outside button $buttonBounds at 1.3x font scale",
            textBounds.left >= buttonBounds.left &&
                textBounds.right <= buttonBounds.right &&
                textBounds.top >= buttonBounds.top &&
                textBounds.bottom <= buttonBounds.bottom,
        )
    }
}
