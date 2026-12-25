package com.securetalk.core.design

import com.securetalk.core.common.model.AudioRoute
import com.securetalk.core.common.model.ConnectionState

/** Single source of truth for Persian user-facing labels (no raw enum names in UI). */
fun AudioRoute.labelFa(): String = when (this) {
    AudioRoute.SPEAKER -> "بلندگو"
    AudioRoute.EARPIECE -> "گوشی"
    AudioRoute.WIRED -> "هدفون سیمی"
    AudioRoute.BLUETOOTH -> "بلوتوث"
}

fun ConnectionState.labelFa(): String = when (this) {
    ConnectionState.ONLINE_CONNECTED -> "متصل به اینترنت"
    ConnectionState.DEGRADED -> "اتصال ضعیف"
    ConnectionState.RECONNECTING -> "در حال اتصال مجدد"
    ConnectionState.LOCAL_AVAILABLE -> "شبکهٔ محلی"
    ConnectionState.OFFLINE -> "آفلاین"
}

/** Maps floor-denial protocol codes to clear Persian text; never leaks English codes. */
fun floorReasonFa(reason: String?): String {
    val r = reason?.trim().orEmpty()
    return when {
        r.equals("revoked", ignoreCase = true) -> "دسترسی به این گروه بسته شده است"
        r.equals("not_approved", ignoreCase = true) -> "هنوز میزبان ورودت را تأیید نکرده است"
        r.equals("busy", ignoreCase = true) -> "کف صحبت در دست دیگران است"
        r.equals("queue_full", ignoreCase = true) -> "صف نوبت صحبت پر است"
        r.equals("rate_limited", ignoreCase = true) -> "درخواست‌های پیاپی زیاد است؛ چند لحظه صبر کنید"
        r.equals("channel_disabled", ignoreCase = true) -> "کانال خاموش است"
        r.equals("Transport unavailable", ignoreCase = true) -> "اتصال صوتی برقرار نیست"
        r.equals("Request timeout", ignoreCase = true) -> "پاسخی از سرور نیامد؛ دوباره تلاش کنید"
        r.startsWith("Sender key", ignoreCase = true) -> "کلید رمزنگاری صدا آماده نشد"
        r.startsWith("Microphone", ignoreCase = true) -> "میکروفون در دسترس نیست"
        r.any { it.code in 0x0600..0x06FF } -> r // already Persian text
        else -> "کف صحبت داده نشد؛ دوباره تلاش کنید"
    }
}
