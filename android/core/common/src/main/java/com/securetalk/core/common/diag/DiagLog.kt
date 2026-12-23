package com.securetalk.core.common.diag

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * In-process diagnostic ring buffer shared by every layer (audio, crypto,
 * transport, local host, session glue, UI).
 *
 * Why it exists: "connected but silent" failures happen deep in the pipeline
 * (mic -> encode -> encrypt -> send -> relay -> decrypt -> decode -> speaker)
 * and every step fails quietly by design. Field debugging without adb needs a
 * single place that records WHAT happened at each checkpoint, exportable as a
 * text file the user can send back.
 *
 * Pure Kotlin, thread-safe, bounded (oldest entries evicted). Media-rate events
 * must be rate-limited by the caller via [shouldLog] so 50 fps audio does not
 * flush the buffer.
 */
object DiagLog {

    data class Entry(val ts: Long, val level: String, val tag: String, val message: String)

    private const val MAX_ENTRIES = 4000

    private val lock = Any()
    private val entries = ArrayDeque<Entry>(MAX_ENTRIES)
    private val counters = HashMap<String, Int>()

    @Volatile
    private var sink: ((Entry) -> Unit)? = null

    private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    /** Optional live sink (the app layer mirrors entries to logcat). */
    fun setSink(listener: ((Entry) -> Unit)?) {
        sink = listener
    }

    fun i(tag: String, message: String) = append("I", tag, message)

    fun w(tag: String, message: String) = append("W", tag, message)

    fun e(tag: String, message: String, error: Throwable? = null) {
        val detail = if (error == null) "" else " (${error.javaClass.simpleName}: ${error.message ?: "no message"})"
        append("E", tag, message + detail)
    }

    /**
     * Rate-limits high-frequency logs: true for the first [first] occurrences of
     * [key], then every [every]-th one. Returns false to skip logging.
     */
    fun shouldLog(key: String, first: Int = 3, every: Int = 100): Boolean {
        synchronized(lock) {
            val n = (counters[key] ?: 0) + 1
            counters[key] = n
            return n <= first || n % every == 0
        }
    }

    private fun append(level: String, tag: String, message: String) {
        val entry = Entry(System.currentTimeMillis(), level, tag, message)
        synchronized(lock) {
            if (entries.size >= MAX_ENTRIES) entries.removeFirst()
            entries.addLast(entry)
        }
        runCatching { sink?.invoke(entry) }
    }

    /** Snapshot of the buffer as human-readable lines, oldest first. */
    fun dump(): String = synchronized(lock) {
        if (entries.isEmpty()) return "no diagnostics captured yet"
        val sb = StringBuilder(entries.size * 96)
        for (e in entries) {
            val time = synchronized(timeFormat) { timeFormat.format(Date(e.ts)) }
            sb.append(time).append(" [").append(e.level).append("] ")
                .append(e.tag).append(": ").append(e.message).append('\n')
        }
        sb.toString()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            counters.clear()
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }
}
