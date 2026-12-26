package de.soerface.raumlicht.diag

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * The app's own log, in memory: the last [maxLines] entries, at most [maxChars] characters (older
 * entries go first). The parts of the app write what helps to understand a problem afterwards
 * (stream statistics, send errors, link changes, the finder, calibration summaries, effects); the
 * Dev build exports it as a text file (see `ui/common/LogExport`). Nothing secret goes in: no
 * Wi-Fi passwords or tokens ([scrub] removes them should a WLED reply carry one).
 */
class LogBuffer(
    private val maxLines: Int = 5_000,
    private val maxChars: Int = 2_000_000,
    private val clock: () -> Long = System::currentTimeMillis,
    zone: ZoneId = ZoneId.systemDefault(),
) {
    private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS").withZone(zone)
    private val entries = ArrayDeque<String>()
    private var chars = 0

    /** Entries dropped because the buffer was full. */
    var dropped = 0L
        private set

    /** Adds an entry: time, [level] (I, W, E), [tag] and [message] (further lines indented). */
    fun add(level: Char, tag: String, message: String) {
        val text = scrub(message).trimEnd().replace("\r\n", "\n").replace("\n", "\n    ")
        val line = "${format.format(Instant.ofEpochMilli(clock()))} $level $tag: $text".take(maxChars)
        synchronized(this) {
            entries.addLast(line)
            chars += line.length + 1
            while (entries.size > maxLines || chars > maxChars) {
                chars -= entries.removeFirst().length + 1
                dropped++
            }
        }
    }

    /** The entries, oldest first. */
    fun lines(): List<String> = synchronized(this) { entries.toList() }

    val size: Int get() = synchronized(this) { entries.size }

    /** The whole log as text: [header] lines first, then the entries. */
    fun text(header: List<String> = emptyList()): String = buildString {
        header.forEach { append(it).append('\n') }
        val (lines, gone) = synchronized(this@LogBuffer) { entries.toList() to dropped }
        if (gone > 0) append("($gone older entries dropped)\n")
        if (header.isNotEmpty()) append('\n')
        lines.forEach { append(it).append('\n') }
    }

    fun clear() = synchronized(this) {
        entries.clear()
        chars = 0
        dropped = 0
    }

    companion object {
        private val SECRET = Regex("(\"(?:psk|pass|password|pwd|token|apikey|key)\"\\s*:\\s*)\"[^\"]*\"", RegexOption.IGNORE_CASE)

        /** [s] with the values of JSON fields that may hold a password or token replaced. */
        fun scrub(s: String): String = SECRET.replace(s) { "${it.groupValues[1]}\"***\"" }
    }
}

/** The app's log (see [LogBuffer]). */
object AppLog {
    val buffer = LogBuffer()

    /** Also gets every entry (level, tag, message), e.g. logcat in the Dev build. */
    @Volatile var mirror: ((Char, String, String) -> Unit)? = null

    fun i(tag: String, message: String) = add('I', tag, message)
    fun w(tag: String, message: String) = add('W', tag, message)
    fun e(tag: String, message: String) = add('E', tag, message)

    private fun add(level: Char, tag: String, message: String) {
        buffer.add(level, tag, message)
        mirror?.let { m -> runCatching { m(level, tag, LogBuffer.scrub(message)) } }
    }
}
