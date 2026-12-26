package de.soerface.raumlicht.wled

import de.soerface.raumlicht.diag.StreamMeter

/** What an output's stream does now, for the diagnostics view and the log. */
data class StreamStats(
    /** "DDP" or "USB". */
    val transport: String,
    val framesSent: Long,
    /** Frames a second and the longest gap over the last seconds. */
    val rate: StreamMeter.Snapshot,
    val sendErrors: Long,
    /** Sends refused once and sent on the retry (DDP: EPERM). */
    val retries: Long = 0,
    /** Datagrams in the second before a refused send, at most (DDP). */
    val maxRateAtError: Int = 0,
    val lastError: String? = null,
    /** Backing off (device offline or sends failing). */
    val backingOff: Boolean = false,
    /** Transport details (USB: the link's counts). */
    val extra: String = "",
) {
    fun format(): String = buildString {
        append("$transport ${rate}, sent $framesSent, errors $sendErrors")
        if (retries > 0) append(", retried $retries")
        if (sendErrors + retries > 0 && maxRateAtError > 0) append(", at most $maxRateAtError datagrams/s before an error")
        if (backingOff) append(", backing off")
        lastError?.let { append(", last error: $it") }
        if (extra.isNotEmpty()) append(" [$extra]")
    }
}
