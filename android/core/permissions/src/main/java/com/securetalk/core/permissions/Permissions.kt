package com.securetalk.core.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat

/** Runtime permissions used by SecureTalk. */
object StPermissions {
    val RECORD_AUDIO = Manifest.permission.RECORD_AUDIO
    val POST_NOTIFICATIONS: String? =
        if (Build.VERSION.SDK_INT >= 33) Manifest.permission.POST_NOTIFICATIONS else null

    val requiredList: List<String> = buildList {
        add(RECORD_AUDIO)
        POST_NOTIFICATIONS?.let { add(it) }
    }
}

fun hasPermission(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * Compose helper: requests [permissions] in order and reports grant status.
 * Uses only stable ActivityResult APIs (no accompanist).
 *
 * Already-granted permissions are skipped. The previous version launched the
 * request chain on every entry to the screen, unconditionally, and reported a
 * denial of ANY permission as total failure. On Android 13+ the list contains
 * POST_NOTIFICATIONS after RECORD_AUDIO, so a user who declined notifications
 * left `micGranted = false` forever — the PTT button stayed disabled and the
 * microphone was never even opened ("the mic never loads"). Callers that gate
 * on the microphone must therefore pass RECORD_AUDIO only; optional
 * permissions are requested separately.
 */
@Composable
fun RequestPermissions(
    permissions: List<String>,
    onAllGranted: () -> Unit = {},
    onDenied: () -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val pending = remember(permissions) {
        permissions.filterNot { hasPermission(context, it) }
    }
    var index by remember { mutableStateOf(0) }
    var anyDenied by remember { mutableStateOf(false) }
    var started by remember { mutableStateOf(false) }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (!isGranted) anyDenied = true
        val next = index + 1
        if (next < pending.size) {
            index = next
        } else if (anyDenied || !isGranted) {
            onDenied()
        } else {
            onAllGranted()
        }
    }

    LaunchedEffect(Unit) {
        if (pending.isEmpty()) {
            onAllGranted()
        } else {
            started = true
            index = 0
            launcher.launch(pending[0])
        }
    }

    LaunchedEffect(index) {
        if (started && index > 0) {
            pending.getOrNull(index)?.let { launcher.launch(it) }
        }
    }
}
