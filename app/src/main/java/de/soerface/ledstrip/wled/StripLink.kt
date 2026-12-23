package de.soerface.ledstrip.wled

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlin.coroutines.coroutineContext

/** Whether the device follows the realtime stream, as far as it tells (WLED's `/json/info`). */
interface StripLink {
    /** False if the device says it is not following (not in realtime mode, or not answering); true if unknown. */
    fun following(): Boolean

    /** The current state in words (for messages and details). */
    fun describe(): String
}

/**
 * Polls WLED's `/json/info` every [intervalMillis] while running ([run]) and tells whether the
 * strip follows our stream: `live` is true while WLED receives realtime data. Not following:
 * `live` turned false after it had been true (so a firmware that never reports it does not block
 * anything), or no answer for [unreachableAfterMillis] (a request that hangs counts as no answer).
 */
class WledLinkMonitor(
    private val info: suspend () -> WledInfo,
    private val clock: () -> Long = System::nanoTime,
    private val intervalMillis: Long = 1_000,
    private val unreachableAfterMillis: Long = 3_000,
) : StripLink {
    private var started = false
    private var startedAt = 0L
    private var lastAnswerAt = 0L
    private var answered = false
    private var live: Boolean? = null
    private var seenLive = false
    private var mode = ""
    private var notLiveSince = 0L

    var polls = 0
        @Synchronized get
        private set
    var failures = 0
        @Synchronized get
        private set
    /** Times `live` went from true to false. */
    var liveDrops = 0
        @Synchronized get
        private set
    private var lastError: String? = null

    /** Polls until cancelled. */
    suspend fun run() {
        synchronized(this) {
            started = true
            startedAt = clock()
            lastAnswerAt = 0L
            answered = false
            live = null
        }
        while (coroutineContext.isActive) {
            try {
                val i = info()
                synchronized(this) {
                    polls++
                    lastAnswerAt = clock()
                    answered = true
                    if (seenLive && live == true && !i.live) {
                        liveDrops++
                        notLiveSince = lastAnswerAt
                    }
                    live = i.live
                    if (i.live) seenLive = true
                    mode = i.lm
                    lastError = null
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(this) {
                    polls++
                    failures++
                    lastError = e.message ?: e.toString()
                }
            }
            delay(intervalMillis)
        }
    }

    @Synchronized
    override fun following(): Boolean {
        if (!started) return true
        val since = if (answered) lastAnswerAt else startedAt
        if (clock() - since > unreachableAfterMillis * 1_000_000) return false
        return !(seenLive && live == false)
    }

    @Synchronized
    override fun describe(): String {
        if (!started) return "WLED not polled"
        val now = clock()
        val since = if (answered) lastAnswerAt else startedAt
        return when {
            now - since > unreachableAfterMillis * 1_000_000 ->
                "WLED did not answer for %.0f s%s".format((now - since) / 1e9, lastError?.let { ": $it" } ?: "")
            seenLive && live == false -> "WLED left realtime mode (no stream arriving)"
            live == true -> "WLED live${if (mode.isNotBlank()) " ($mode)" else ""}"
            else -> "WLED answering"
        }
    }

    /** Poll statistics for the details. */
    @Synchronized
    fun summary(): String =
        "WLED polls $polls, failed $failures, left realtime $liveDrops times" + if (polls > 0 && !seenLive) ", never reported live" else ""
}
