package com.securetalk.core.design

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.content.FileProvider
import com.securetalk.core.common.diag.DiagLog
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports the in-process [DiagLog] as a text file and opens the system share
 * sheet, so a field report can be sent back without adb.
 *
 * The report contains only pipeline checkpoints (mic levels, encode sizes,
 * crypto/key events, relay decisions, playback state) — never plaintext audio.
 */
object DiagExport {

    fun buildReport(context: Context): String {
        val version = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        }.getOrDefault("?")
        val stamp = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        return buildString {
            appendLine("WakiTaki diagnostic report")
            appendLine("time: $stamp")
            appendLine("app version: $version")
            appendLine(
                "device: ${Build.MANUFACTURER} ${Build.MODEL} (Android ${Build.VERSION.RELEASE}, SDK ${Build.VERSION.SDK_INT})",
            )
            appendLine("entries: ${DiagLog.size()}")
            appendLine("----------------------------------------")
            append(DiagLog.dump())
        }
    }

    fun exportFile(context: Context): File {
        val dir = File(context.cacheDir, "diag").apply { mkdirs() }
        val name = "wakitaki-diag-" + SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date()) + ".txt"
        val file = File(dir, name)
        file.writeText(buildReport(context))
        return file
    }

    /** Writes the report to a shareable file and opens the system share sheet. */
    fun share(context: Context) {
        runCatching {
            val file = exportFile(context)
            val uri = FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, "WakiTaki diagnostic report")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val chooser = Intent.createChooser(send, "ارسال گزارش عیب‌یابی").apply {
                if (context !is android.app.Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(chooser)
        }
    }
}
