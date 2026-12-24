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
    private val throughput = HashMap<String, Throughput>()
    private val lastEmit = HashMap<String, Long>()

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

    /** Running packet counter plus a tumbling one-second rate window. */
    class Throughput internal constructor() {
        @Volatile var total: Long = 0
            private set
        @Volatile var bytes: Long = 0
            private set
        @Volatile var currentSecond: Long = -1
            private set
        @Volatile var thisSecond: Int = 0
            private set
        @Volatile var lastSecond: Int = 0
            private set
        @Volatile var peakPerSecond: Int = 0
            private set

        internal fun record(size: Int): Unit = synchronized(this) {
            val now = System.currentTimeMillis() / 1000
            if (now != currentSecond) {
                if (currentSecond > 0) lastSecond = thisSecond
                // A gap of more than one second means the flow stopped, not that
                // the rate was averaged: report an empty window rather than a lie.
                if (now - currentSecond > 1 && currentSecond > 0) lastSecond = 0
                currentSecond = now
                thisSecond = 0
            }
            total++
            bytes += size
            thisSecond++
            if (thisSecond > peakPerSecond) peakPerSecond = thisSecond
        }

        /** True when packets are actually flowing right now (current window non-empty). */
        val flowing: Boolean get() = thisSecond > 0
    }

    /**
     * Counts every high-rate event even when the log line itself is sampled.
     *
     * Rate limiting ([shouldLog]) only decides whether a LINE is written, so a
     * field report showing "1 media relay per 2 s" next to a sender producing
     * 50 frames/s is ambiguous: it may be the sampler, not the pipeline. Counting
     * here makes the real throughput visible in [dump] regardless of sampling.
     */
    fun tick(key: String, bytes: Int = 0): Throughput = synchronized(lock) {
        val stat = throughput.getOrPut(key) { Throughput() }
        stat.record(bytes)
        stat
    }

    /** Called by [tick]; true when at most [everyMs] elapsed since the last call for [key]. */
    fun tickSampled(key: String, everyMs: Long): Boolean = synchronized(lock) {
        val now = System.currentTimeMillis()
        val last = lastEmit[key] ?: 0L
        if (now - last < everyMs) return false
        lastEmit[key] = now
        true
    }

    /** Per-key counters as they stand right now, for a log line. */
    fun stat(key: String): Throughput? = synchronized(lock) { throughput[key] }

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
        if (throughput.isNotEmpty()) {
            sb.append('\n').append("---- throughput (counted, not sampled) ----").append('\n')
            throughput.entries.sortedBy { it.key }.forEach { (key, stat) ->
                sb.append(key).append(": total=").append(stat.total)
                    .append(" bytes=").append(stat.bytes)
                    .append(" lastSecond=").append(stat.lastSecond)
                    .append(" peakPerSecond=").append(stat.peakPerSecond)
                    .append('\n')
            }
        }
        sb.toString()
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
            counters.clear()
            throughput.clear()
            lastEmit.clear()
        }
    }

    fun size(): Int = synchronized(lock) { entries.size }
}
