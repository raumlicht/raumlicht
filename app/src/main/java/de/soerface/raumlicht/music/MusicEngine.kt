package de.soerface.raumlicht.music

/** Audio for the [MusicEngine]: 16-bit mono blocks with their time on the monotonic clock. */
interface AudioInput {
    val sampleRate: Int

    /** Opens the input; false if it cannot (no permission, busy). */
    fun open(): Boolean

    /** Reads up to [buf].size samples (blocking); the count, or a negative number on an error. */
    fun read(buf: ShortArray): Int

    /**
     * Monotonic clock seconds ([System.nanoTime]) minus stream seconds (samples read / rate),
     * i.e. when sample 0 was captured; NaN if not known yet.
     */
    fun clockOffset(): Double

    fun close()
}

/**
 * Runs an [AudioInput] through a [MusicAnalyzer] on its own thread (from [start] to [stop]),
 * reading 10 ms blocks; [snapshot] gives another thread the latest results. The thread
 * allocates nothing per block.
 */
class MusicEngine(private val makeInput: () -> AudioInput) {
    private val shared = MusicState()
    private val lock = Any()
    @Volatile private var thread: Thread? = null
    @Volatile private var fresh = false

    /** Set when the input failed (null while fine). */
    @Volatile var error: String? = null
        private set

    val running: Boolean get() = thread != null

    fun start() {
        if (thread != null) return
        error = null
        val t = Thread({ run() }, "music")
        t.isDaemon = true
        thread = t
        t.start()
    }

    fun stop() {
        val t = thread ?: return
        thread = null
        t.interrupt()
        synchronized(lock) { fresh = false }
    }

    /** Copies the latest results into [into]; false if nothing runs (or nothing came yet). */
    fun snapshot(into: MusicState): Boolean = synchronized(lock) {
        if (!fresh) return false
        into.copyFrom(shared)
        true
    }

    private fun run() {
        val me = Thread.currentThread()
        val input = makeInput()
        try {
            if (!input.open()) {
                error = "The microphone could not be opened"
                return
            }
            val analyzer = MusicAnalyzer(input.sampleRate)
            val local = MusicState()
            val buf = ShortArray(input.sampleRate / 100)
            while (thread === me && !me.isInterrupted) {
                val n = input.read(buf)
                if (n < 0) {
                    error = "The microphone stopped ($n)"
                    break
                }
                if (n == 0) continue
                analyzer.process(buf, 0, n)
                analyzer.publish(local)
                local.clockOffset = input.clockOffset().let { if (it.isNaN()) System.nanoTime() / 1e9 - analyzer.samples / input.sampleRate.toDouble() else it }
                synchronized(lock) {
                    shared.copyFrom(local)
                    fresh = true
                }
            }
        } catch (e: InterruptedException) {
            // stopped
        } catch (e: Exception) {
            error = e.message ?: e.toString()
        } finally {
            try { input.close() } catch (e: Exception) {}
            if (thread === me) thread = null
            synchronized(lock) { fresh = false }
        }
    }
}

/**
 * The demo rooms' music: a [SyntheticBeat] (124 BPM) played in real time (not audible: it goes
 * straight to the analyzer), so music reaction can be tried without a microphone or a party.
 */
class DemoAudioInput(private val beat: SyntheticBeat = SyntheticBeat(bpm = 124.0)) : AudioInput {
    override val sampleRate: Int get() = beat.sampleRate
    private var start = 0L
    private var pos = 0L

    override fun open(): Boolean {
        start = System.nanoTime()
        pos = 0
        return true
    }

    override fun read(buf: ShortArray): Int {
        // the block is "captured" when its last sample has been played
        val due = start + (pos + buf.size) * 1_000_000_000L / sampleRate
        val wait = due - System.nanoTime()
        if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        beat.render(buf, 0, pos, buf.size)
        pos += buf.size
        return buf.size
    }

    override fun clockOffset(): Double = start / 1e9

    override fun close() {}
}
