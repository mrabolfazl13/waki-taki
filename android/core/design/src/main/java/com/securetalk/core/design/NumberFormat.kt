package com.securetalk.core.design

/**
 * Persian (Eastern Arabic) numerals for UI text.
 *
 * The app is Persian-first, so every number the user reads — member counts,
 * positions in the floor queue, device counts, timestamps — is rendered with
 * Persian digits. Identifiers that must stay machine-readable (channel UUIDs,
 * device IDs, invite codes) deliberately keep their Latin form and should not
 * pass through these helpers.
 */
private const val PERSIAN_ZERO = '\u06F0' // ۰

private fun String.toPersianDigits(): String {
    if (isEmpty()) return this
    val out = CharArray(length)
    for (i in indices) {
        val c = this[i]
        out[i] = if (c in '0'..'9') (PERSIAN_ZERO + (c - '0')) else c
    }
    return String(out)
}

/** `14` → `۱۴` */
fun Int.faNum(): String = toString().toPersianDigits()

/** `1849201` → `۱۸۴۹۲۰۱` */
fun Long.faNum(): String = toString().toPersianDigits()

/** Converts Latin digits inside an already-formatted string. */
fun String.faNum(): String = toPersianDigits()

/**
 * Formats a 24h timestamp as Persian-friendly relative text: "الان", "۳ دقیقه
 * پیش", "۲ ساعت پیش", or a Persian-digit clock for older values.
 */
fun relativeFa(ageMillis: Long): String = when {
    ageMillis < 0L -> "الان"
    ageMillis < 60_000L -> "الان"
    ageMillis < 3_600_000L -> "${(ageMillis / 60_000L).toInt().faNum()} دقیقه پیش"
    ageMillis < 86_400_000L -> "${(ageMillis / 3_600_000L).toInt().faNum()} ساعت پیش"
    else -> "${(ageMillis / 86_400_000L).toInt().faNum()} روز پیش"
}
