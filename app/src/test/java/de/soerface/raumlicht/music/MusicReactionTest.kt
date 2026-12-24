package de.soerface.raumlicht.music

import de.soerface.raumlicht.effects.ChaseEffect
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectPalette
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectPlayer
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.ModInputs
import de.soerface.raumlicht.effects.Modulations
import de.soerface.raumlicht.effects.MusicReaction
import de.soerface.raumlicht.effects.RippleEffect
import de.soerface.raumlicht.effects.Scenes3D
import de.soerface.raumlicht.effects.SpectrumEffect
import de.soerface.raumlicht.effects.SpinEffect
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import kotlin.math.abs
import kotlin.math.floor

class MusicReactionTest {
    private class NullOutput(override val ledCount: Int) : LedOutput {
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() {}
        override fun close() {}
    }

    private fun line(n: Int = 60) = EffectSpace(FloatArray(n) { it * 5f }, FloatArray(n) { 0f })

    private fun player(space: EffectSpace) = EffectPlayer(space, NullOutput(space.size), CoroutineScope(Dispatchers.Unconfined))

    /** A locked clock: [bpm], beat 0 at stream time 0, stream = clock time. */
    private fun clock(bpm: Double) = MusicState().apply {
        locked = true; silent = false; period = 60.0 / bpm; this.bpm = bpm.toFloat(); anchor = 0.0; anchorIndex = 0; epoch = 1
    }

    @Test
    fun clockFiresItsBeatsTheLatencyAhead() {
        val r = MusicReactor().apply { latency = 0.08 }
        val s = clock(120.0)
        val fired = ArrayList<Double>()
        var seen = 0L
        var t = 1.0
        while (t < 5.0) {
            r.update(t, s, on = true)
            if (r.inputs.beats != seen) { seen = r.inputs.beats; fired.add(t) }
            t += 0.02
        }
        // no triggers heard: beats at 1.5, 2.0, … are filled in at the first frame at or after 80 ms (+ half a frame) before them
        assertEquals(8, fired.size)
        for ((k, f) in fired.withIndex()) {
            val beat = 1.5 + 0.5 * k
            assertTrue("beat $beat fired at $f", f >= beat - 0.09 - 1e-9 && f < beat - 0.09 + 0.02)
        }
        // while the clock runs, triggers (heard kicks, off-beats) do not fire beats of their own
        val q = MusicReactor()
        val s2 = clock(120.0)
        t = 1.0
        var heard = 0L
        val firedQ = ArrayList<Double>()
        while (t < 5.0) {
            if ((t * 100).toLong() % 25 == 0L) { heard++; s2.triggers = heard; s2.lastTrigger = t }
            q.update(t, s2, on = true)
            if (q.inputs.beats.toInt() != firedQ.size) firedQ.add(t)
            t += 0.02
        }
        assertEquals(8, firedQ.size)
        assertEquals(0L, q.triggerBeats)
    }

    @Test
    fun triggersFireAtOnceWithoutATempo() {
        val r = MusicReactor()
        val s = MusicState().apply { silent = false }
        var t = 0.0
        repeat(10) { r.update(t, s, on = true); t += 0.02 }
        assertEquals(0L, r.inputs.beats)
        // a kick heard 3 ms ago: the very next frame fires, no clock needed
        s.triggers = 1; s.lastTrigger = t - 0.003
        r.update(t, s, on = true)
        assertEquals(1L, r.inputs.beats)
        assertTrue(r.inputs.beating && !r.inputs.locked)
        assertEquals(1f, r.inputs.beat, 1e-6f)
        // a second trigger 60 ms later is the same beat (refractory), one 300 ms later is the next
        t += 0.06; s.triggers = 2; s.lastTrigger = t
        r.update(t, s, on = true)
        assertEquals(1L, r.inputs.beats)
        t += 0.24; s.triggers = 3; s.lastTrigger = t
        r.update(t, s, on = true)
        assertEquals(2L, r.inputs.beats)
    }

    @Test
    fun endToEndBeatsLightUpAsTheyAreHeard() {
        // audio blocks (10 ms) and frames (20 ms) interleaved as in the app
        for (bpm in listOf(90.0, 124.0, 150.0)) {
            val beat = SyntheticBeat(bpm = bpm, noise = 0.05)
            val sr = beat.sampleRate
            val a = MusicAnalyzer(sr)
            val st = MusicState()
            val r = MusicReactor()
            val buf = ShortArray(480)
            var pos = 0L
            var seen = 0L
            val shown = ArrayList<Double>()
            for (frame in 0 until 30 * 50) {
                val now = frame * 0.02
                while (pos + buf.size <= now * sr) {
                    beat.render(buf, 0, pos, buf.size); a.process(buf, 0, buf.size); pos += buf.size
                }
                a.publish(st)
                st.clockOffset = 0.0
                r.update(now, st, on = true)
                if (r.inputs.beats != seen) { seen = r.inputs.beats; shown.add(now) }
            }
            val truth = beat.beats(0.0, 29.9)
            // each true beat: the frame that fired for it (within 45 ms after it)
            val delays = truth.mapNotNull { b -> shown.firstOrNull { it >= b - 0.02 && it <= b + 0.045 }?.let { it - b } }
            val extra = shown.count { s -> truth.none { s >= it - 0.02 && s <= it + 0.045 } }
            println("%.0f BPM end to end: %d of %d beats shown (first at %.0f ms), %d extra; frame minus beat: mean %+.1f ms, max %.1f ms (frames 20 ms apart, audio blocks 10 ms); %d by trigger, %d filled in by the clock"
                .format(bpm, delays.size, truth.size, (shown.first() - truth.first()) * 1000, extra, delays.average() * 1000, delays.maxOf { it } * 1000, r.triggerBeats, r.clockBeats))
            // a beat may be missed before the tempo is locked (no fill-in yet), none after
            assertTrue(delays.size >= truth.size - 2)
            assertEquals(0, extra)
            // the first beat too: the first frame after it was heard
            assertTrue(shown.first() - truth.first() < 0.045)
        }
    }

    @Test
    fun silenceAndOffFadeTheMusicOut() {
        val r = MusicReactor()
        val s = clock(120.0)
        var t = 0.0
        repeat(50) { r.update(t, s, true); t += 0.02 }
        assertEquals(1f, r.inputs.live, 1e-6f)
        s.silent = true
        repeat(50) { r.update(t, s, true); t += 0.02 }
        assertEquals(0f, r.inputs.live, 1e-6f)
        // no music: brightness modulations rest at 1 (the effect plays as set)
        val p = EffectParams(modulations = listOf(MusicReaction.BASS_BRIGHTNESS.of(0.8f)), reactionsSet = true)
        assertEquals(1f, Modulations.brightness(p, r.inputs), 1e-6f)
    }

    @Test
    fun modulationsApplyWithTheMusic() {
        val inputs = ModInputs().apply { live = 1f; bass = 0f; level = 1f }
        val p = EffectParams(size = 0.2f, modulations = listOf(MusicReaction.BASS_BRIGHTNESS.of(0.5f), MusicReaction.LEVEL_SIZE.of(0.5f)), reactionsSet = true)
        assertEquals(0.5f, Modulations.brightness(p, inputs), 1e-6f)
        inputs.bass = 1f
        assertEquals(1f, Modulations.brightness(p, inputs), 1e-6f)
        assertEquals(0.6f, Modulations.apply(p, inputs).size, 1e-6f)
        inputs.live = 0.5f
        assertEquals(0.4f, Modulations.apply(p, inputs).size, 1e-6f)
        // defaults per kind until the user picks reactions; then exactly the picked ones (maybe none)
        assertEquals(EffectKind.RIPPLE.musicDefaults, Modulations.effective(EffectParams(), EffectKind.RIPPLE))
        assertEquals(emptyList<Any>(), Modulations.effective(EffectParams(reactionsSet = true), EffectKind.RIPPLE))
    }

    /** Drives [p] for [seconds] at 50 fps with [inputs] beating at [bpm] (beat 0 at t = 0); [each] after every frame. */
    private fun drive(p: EffectPlayer, inputs: ModInputs, bpm: Double, seconds: Double, each: (Double) -> Unit = {}) {
        val period = 60.0 / bpm
        inputs.apply { live = 1f; locked = true; beating = true; this.bpm = bpm.toFloat(); beatPeriod = period }
        p.inputs = inputs
        var t = 0.0
        while (t < seconds) {
            val n = floor(t / period + 1e-9).toLong()
            if (n + 1 != inputs.beats) {
                inputs.beats = n + 1
                inputs.beatInBar = Math.floorMod(n, 4L).toInt()
                if (inputs.beatInBar == 0) inputs.bars++
            }
            inputs.beatPhase = ((t - n * period) / period).toFloat()
            p.advance(0.02)
            t += 0.02
            each(t)
        }
    }

    @Test
    fun rippleFiresAShellPerBeatAndDropsItsTimedOnes() {
        val space = line()
        val p = player(space)
        p.effect = RippleEffect()
        p.params = EffectKind.RIPPLE.defaults.copy(originX = 0f, originY = 0.5f, modulations = listOf(MusicReaction.BEAT.of(1f)), reactionsSet = true)
        val out = IntArray(space.size)
        val litNearOrigin = ArrayList<Boolean>()
        // 120 BPM: a ring leaves the origin every 0.5 s; just after each beat the LEDs at the origin light
        drive(p, ModInputs(), 120.0, 4.0) { t ->
            p.renderInto(out)
            val ph = (t % 0.5)
            if (t > 0.4 && ph in 0.02..0.04) litNearOrigin.add(out[0] != 0)
        }
        assertTrue(litNearOrigin.size >= 7 && litNearOrigin.all { it })
        // without music it rings on its own timer again
        val q = player(space)
        q.effect = RippleEffect()
        q.params = p.params
        q.advance(0.05)
        q.renderInto(out)
        assertTrue(out[0] != 0)
    }

    @Test
    fun chaseStepsOnTheBeat() {
        val space = line()
        val p = player(space)
        p.effect = ChaseEffect()
        p.params = EffectKind.CHASE.defaults.copy(modulations = listOf(MusicReaction.BEAT.of(1f)), reactionsSet = true)
        val times = ArrayList<Pair<Double, Double>>()
        drive(p, ModInputs(), 120.0, 3.0) { t -> times.add(t to p.time) }
        // in the second half of each beat the time stands still; over a beat it moves one beat's worth (0.5 s)
        val stillness = times.zipWithNext().filter { (a, _) -> a.first > 1.0 && (a.first % 0.5) in 0.3..0.46 }.maxOf { (a, b) -> b.second - a.second }
        assertTrue("moves between beats: $stillness", stillness < 1e-3)
        val at = { s: Double -> times.minByOrNull { abs(it.first - s) }!!.second }
        assertEquals(0.5, at(2.45) - at(1.95), 0.01)
    }

    @Test
    fun spinTurnsOncePerBarStartingOnTheDownbeat() {
        val space = Scenes3D.space(Scenes3D.room())
        val p = player(space)
        p.effect = SpinEffect()
        p.params = EffectKind.SPIN.defaults.copy(speed = 0.2f, modulations = listOf(MusicReaction.TEMPO.of(0.1f)), reactionsSet = true)
        val phases = ArrayList<Double>()
        drive(p, ModInputs(), 128.0, 20.0) { t ->
            val bar = 4 * 60.0 / 128
            if (t > 12 && (t % bar) < 0.02) phases.add((p.time / SpinEffect.PERIOD) % 1.0)
        }
        println("Spin, tempo per bar at 128 BPM: phase at the downbeats ${phases.map { "%.3f".format(it) }}")
        assertTrue(phases.isNotEmpty() && phases.all { minOf(it, 1 - it) < 0.03 })
    }

    @Test
    fun sparklesAndPaletteSteps() {
        val space = line(200)
        val p = player(space)
        p.effect = EffectKind.PLASMA.create()
        p.params = EffectKind.PLASMA.defaults.copy(palette = EffectPalette.OCEAN, modulations = listOf(MusicReaction.SPARKLE.of(1f), MusicReaction.PALETTE.of(1f)), reactionsSet = true)
        val inputs = ModInputs().apply { highs = 1f }
        val out = IntArray(space.size)
        var white = 0
        drive(p, inputs, 120.0, 2.1) { p.renderInto(out); white += out.count { it == 0xFFFFFF } }
        assertTrue("sparkles: $white", white > 0)
        // two bars at 120 BPM (2 s): the palette stepped twice (bars 1 and 2), via the frame's parameters
        val now = Modulations.apply(p.params, inputs, p.params.modulations, 2).palette
        assertEquals(EffectPalette.entries[(EffectPalette.OCEAN.ordinal + 2) % EffectPalette.entries.size], now)
    }

    @Test
    fun spectrumPutsTheBassAtTheBottom() {
        val g = Scenes3D.line(50, 0f, 0f, 0f, 0f, 2f, 0f)
        val space = Scenes3D.space(g)
        val e = SpectrumEffect()
        val inputs = ModInputs().apply { live = 1f }
        for (b in 0 until ModInputs.BANDS) inputs.bands[b] = if (b < 4) 1f else 0f
        e.listen(inputs)
        val out = IntArray(space.size)
        e.render(0.0, space, EffectKind.SPECTRUM.defaults, out)
        val bottom = (0 until space.size).minByOrNull { space.y[it] }!!
        val top = (0 until space.size).maxByOrNull { space.y[it] }!!
        assertTrue(out[bottom] != 0)
        assertEquals(0, out[top])
        // bars: horizontally along, level as height
        val bars = EffectKind.SPECTRUM.defaults.copy(bars = true)
        e.render(0.0, space, bars, out)
    }

    @Test
    fun perFrameMusicPathAllocatesLittle() {
        val space = Scenes3D.space(Scenes3D.room())
        val beat = SyntheticBeat()
        val a = MusicAnalyzer(beat.sampleRate)
        val st = MusicState()
        val r = MusicReactor()
        val p = player(space)
        p.effect = RippleEffect()
        p.params = EffectKind.RIPPLE.defaults
        val out = IntArray(space.size)
        val buf = ShortArray(480)
        var pos = 0L
        var check = 0L
        fun frames(n: Int) {
            repeat(n) { f ->
                // two 10 ms blocks per 20 ms frame
                repeat(2) { beat.render(buf, 0, pos, buf.size); a.process(buf, 0, buf.size); pos += buf.size }
                a.publish(st)
                p.inputs = r.update(pos / beat.sampleRate.toDouble(), st, true)
                p.advance(0.02)
                p.renderInto(out)
                check += out[f % out.size]
            }
        }
        frames(500)
        val mx = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val id = Thread.currentThread().id
        val before = mx.getThreadAllocatedBytes(id)
        val t0 = System.nanoTime()
        frames(1500)
        val ms = (System.nanoTime() - t0) / 1e6
        val bytes = mx.getThreadAllocatedBytes(id) - before
        println("30 s (1500 frames, %d LEDs, Ripple + bass size): %.0f ms, %.1f bytes/frame (the modulated parameters' copy), checksum %d"
            .format(space.size, ms, bytes / 1500.0, check))
        assertTrue(bytes / 1500.0 < 200)
    }
}
