package de.soerface.raumlicht.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToLong

/** Beat tracking on synthetic beats: tempo, predicted beat times, swing, noise, tempo change, silence. */
class BeatTrackingTest {
    class Result(
        /** Predicted minus true beat time, s, per evaluated beat. */
        val errors: List<Double>,
        /** Beats evaluated while not locked (missed). */
        val missed: Int,
        val bpm: Float,
        /** First time the clock locked, s. */
        val lockAt: Double,
    ) {
        val maxAbs get() = errors.maxOfOrNull { abs(it) } ?: Double.NaN
        val mean get() = errors.average()
        val meanAbs get() = errors.map { abs(it) }.average()
        override fun toString() = "bpm %.2f, lock at %.1f s, %d beats: mean %+.1f ms, mean |e| %.1f ms, max |e| %.1f ms, missed %d"
            .format(bpm, lockAt, errors.size, mean * 1000, meanAbs * 1000, maxAbs * 1000, missed)
    }

    /**
     * Feeds [beat] for [seconds] in 10 ms blocks (like the microphone). For each true beat from
     * [evalFrom] on, takes the clock as it was [lead] s before the beat (what the effects use: the
     * beat is predicted, not heard yet) and compares its beat nearest to the true one.
     */
    fun track(beat: SyntheticBeat, seconds: Double, evalFrom: Double, lead: Double = 0.15, evalTo: Double = seconds, debug: Boolean = false): Result {
        val sr = beat.sampleRate
        val a = MusicAnalyzer(sr)
        val st = MusicState()
        val block = sr / 100
        val buf = ShortArray(block)
        val truth = beat.beats(evalFrom, evalTo)
        var next = 0
        val errors = ArrayList<Double>()
        var missed = 0
        var lockAt = Double.NaN
        var pos = 0L
        val total = (seconds * sr).toLong()
        while (pos < total) {
            beat.render(buf, 0, pos, block)
            a.process(buf, 0, block)
            pos += block
            a.publish(st)
            val now = pos / sr.toDouble()
            if (st.locked && lockAt.isNaN()) lockAt = now
            if (debug && pos % (sr / 4) == 0L && now > 12) println("  t %.2f bpm %.2f conf %.2f per %.2f locked %s".format(now, st.bpm, st.confidence, st.periodicity, st.locked))
            // the beats whose prediction time has come: use the clock as it is now
            while (next < truth.size && truth[next] - lead <= now) {
                val b = truth[next++]
                if (!st.locked) { missed++; continue }
                val n = st.anchorIndex + ((b - st.anchor) / st.period).roundToLong()
                errors.add(st.beatTime(n) - b)
                if (debug && abs(st.beatTime(n) - b) > 0.005) println("  beat at %.3f: error %+.1f ms, bpm %.2f".format(b, (st.beatTime(n) - b) * 1000, st.bpm))
            }
        }
        println("  confidence %.2f periodicity %.2f".format(st.confidence, st.periodicity)); return Result(errors, missed, st.bpm, lockAt)
    }

    private fun assertTracks(name: String, r: Result, bpm: Double, tolerance: Double = 0.025) {
        println("$name: $r")
        assertEquals("$name tempo", bpm, r.bpm.toDouble(), bpm * 0.01)
        assertEquals("$name missed", 0, r.missed)
        assertTrue("$name: max error ${r.maxAbs}", r.maxAbs <= tolerance)
    }

    @Test
    fun locksOnCleanBeatsAtSeveralTempos() {
        for (bpm in listOf(90.0, 124.0, 150.0)) {
            val r = track(SyntheticBeat(bpm = bpm), 30.0, evalFrom = 10.0)
            assertTracks("$bpm BPM", r, bpm)
            assertTrue("locks within 8 s: ${r.lockAt}", r.lockAt < 8.0)
        }
    }

    @Test
    fun at44kHz() {
        assertTracks("124 BPM at 44.1 kHz", track(SyntheticBeat(sampleRate = 44100, bpm = 124.0), 30.0, 10.0), 124.0)
    }

    @Test
    fun withNoise() {
        // noise RMS 0.08: about 12 dB below the beat's RMS
        for (bpm in listOf(90.0, 124.0, 150.0)) {
            assertTracks("$bpm BPM + noise", track(SyntheticBeat(bpm = bpm, noise = 0.08), 30.0, 10.0), bpm)
        }
    }

    @Test
    fun withLoudNoise() {
        // noise as loud as the beat (RMS 0.2): a crowd talking over it
        assertTracks("124 BPM + loud noise", track(SyntheticBeat(bpm = 124.0, noise = 0.2), 30.0, 10.0), 124.0)
    }

    @Test
    fun runsOnThroughABreakdown() {
        // 4 bars (7.7 s) without kick, snare and bass: the clock keeps going on the hi-hats and its own period
        val beat = SyntheticBeat(bpm = 124.0, breaks = listOf(14.0 to 21.7))
        assertTracks("124 BPM, breakdown 14-21.7 s", track(beat, 30.0, evalFrom = 10.0), 124.0)
    }

    @Test
    fun withSwing() {
        for (bpm in listOf(90.0, 124.0)) {
            assertTracks("$bpm BPM swung", track(SyntheticBeat(bpm = bpm, swing = 1.0), 30.0, 10.0), bpm)
        }
    }

    @Test
    fun quietRoom() {
        assertTracks("124 BPM at -26 dB", track(SyntheticBeat(bpm = 124.0, gain = 0.05, noise = 0.002), 30.0, 10.0), 124.0)
    }

    @Test
    fun followsATempoChange() {
        val beat = SyntheticBeat(bpm = 120.0, changeAt = 15.0, bpm2 = 132.0)
        assertTracks("120 → 132 BPM, before", track(beat, 15.0, 8.0), 120.0)
        val r = track(beat, 40.0, evalFrom = 24.0)
        assertTracks("120 → 132 BPM, after", r, 132.0)
    }

    @Test
    fun silenceUnlocksAndMusicRelocks() {
        val beat = SyntheticBeat(bpm = 124.0, silences = listOf(12.0 to 20.0))
        val sr = beat.sampleRate
        val a = MusicAnalyzer(sr)
        val st = MusicState()
        val block = sr / 100
        val buf = ShortArray(block)
        var pos = 0L
        var silentAt = Double.NaN
        var unlockedAt = Double.NaN
        var relockAt = Double.NaN
        while (pos < 34L * sr) {
            beat.render(buf, 0, pos, block)
            a.process(buf, 0, block)
            pos += block
            a.publish(st)
            val now = pos / sr.toDouble()
            if (now in 12.0..20.0) {
                if (st.silent && silentAt.isNaN()) silentAt = now
                if (!st.locked && unlockedAt.isNaN()) unlockedAt = now
            }
            if (now > 20.0 && st.locked && relockAt.isNaN()) relockAt = now
            if (now in 11.0..12.0) assertTrue("locked before the silence", st.locked)
        }
        println("silence at 12 s: silent at %.2f s, unlocked at %.2f s; music at 20 s: relocked at %.2f s".format(silentAt, unlockedAt, relockAt))
        assertTrue(silentAt - 12.0 < 2.0)
        assertTrue(unlockedAt - 12.0 < 2.0)
        assertTrue(relockAt - 20.0 < 7.0)
        assertTracks("after the silence", track(beat, 34.0, evalFrom = 27.0), 124.0)
    }

    @Test
    fun noBeatInNoise() {
        val sr = 48000
        val a = MusicAnalyzer(sr)
        val st = MusicState()
        val buf = ShortArray(480)
        var pos = 0L
        var lockedFrames = 0
        while (pos < 20L * sr) {
            for (i in buf.indices) buf[i] = (SyntheticBeat.hashNoise(pos + i) * 0.4 * 32767).toInt().toShort()
            a.process(buf, 0, buf.size)
            pos += buf.size
            a.publish(st)
            if (st.locked) lockedFrames++
        }
        println("white noise: locked in $lockedFrames of ${20 * 100} blocks, confidence ${st.confidence}, periodicity ${st.periodicity}")
        assertFalse(st.silent)
        assertTrue(lockedFrames < 100)
    }
}
