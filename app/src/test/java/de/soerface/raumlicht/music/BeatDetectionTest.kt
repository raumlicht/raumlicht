package de.soerface.raumlicht.music

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reactive beat triggers ([BeatDetector] in the [MusicAnalyzer]) on synthetic music with known
 * kick times: the first kick, volume ramps, dense hi-hats with a bass line and chord stabs,
 * broken beats, tempo changes, loud noise; and no triggers in silence or steady noise.
 * Delays are from the kick to the stream time of the newest sample when the trigger fired.
 */
class BeatDetectionTest {
    private fun check(r: DetectionResult, minRecall: Double = 0.97, maxFalse: Int = 0, maxMeanDelay: Double = 0.012, maxDelay: Double = 0.03) {
        println(r)
        assertTrue("${r.name}: recall ${r.recall}", r.recall >= minRecall)
        assertTrue("${r.name}: false ${r.falseTriggers}", r.falseTriggers <= maxFalse)
        assertTrue("${r.name}: mean delay ${r.meanDelay}", r.meanDelay <= maxMeanDelay)
        assertTrue("${r.name}: max delay ${r.maxDelay}", r.maxDelay <= maxDelay)
    }

    @Test
    fun firstKickTriggersAtOnce() {
        for (bpm in listOf(90.0, 124.0, 150.0)) {
            val r = DetectionResult.run("first kick at $bpm BPM", TestTrack(6.0, tempo = listOf(0.0 to bpm), start = 1.0))
            check(r)
            assertTrue("first kick: ${r.firstDelay}", r.firstDelay <= 0.012)
        }
        // a soft kick (808-like, no click) out of a quiet room
        val soft = DetectionResult.run("first soft kick", TestTrack(6.0, start = 1.0, softKick = true, hats = emptySet(), bass = emptySet(), floor = 0.001))
        // a kick without a click (a sine thump): only the low band sees it, a little later; its long
        // thump may trigger again ~120 ms later (triggers only count until the beat clock locks)
        check(soft, maxMeanDelay = 0.02, maxFalse = 2)
        assertTrue(soft.firstDelay <= 0.02)
    }

    @Test
    fun volumeRampsAreFollowed() {
        // -30 dB to 0 dB over 12 s, then back down over 12 s
        val up = TestTrack(26.0, start = 0.5, gainDb = { t -> if (t < 13) -30.0 + 30.0 * (t / 12.0).coerceAtMost(1.0) else -30.0 * ((t - 13) / 12.0).coerceIn(0.0, 1.0) })
        check(DetectionResult.run("ramp -30 → 0 → -30 dB", up))
        // sudden jumps: 0 dB, -24 dB, 0 dB in 4 s steps
        val jumps = TestTrack(16.0, start = 0.5, gainDb = { t -> if ((t / 4).toInt() % 2 == 1) -24.0 else 0.0 })
        // after a drop of 24 dB the first kicks are far below the recent peak: missed until it has passed (~1.3 s)
        check(DetectionResult.run("jumps 0 / -24 dB", jumps), minRecall = 0.75, maxFalse = 1)
    }

    @Test
    fun denseMusic() {
        // 16th hi-hats as loud as half the kick, a 16th bass line, open hats and chord stabs on the off-beats, some noise
        val dense = TestTrack(
            20.0, start = 0.5,
            hats = (0 until 16).toSet(), hatGain = 0.3, openHats = setOf(2, 10),
            bass = setOf(0, 3, 6, 7, 10, 13, 14), bassGain = 0.25,
            stabs = setOf(2, 7, 10, 15), stabGain = 0.2,
            noise = 0.02,
        )
        check(DetectionResult.run("dense (hats, bass, stabs)", dense), minRecall = 0.9, maxFalse = 2)
        // a broken beat: kicks on 1, the "and" of 2 and 3; snares on 2 and 4
        val broken = TestTrack(20.0, start = 0.5, kick = setOf(0, 6, 10), snare = setOf(4, 12), hats = (0 until 16 step 2).toSet(), bass = setOf(0, 6, 10, 14))
        check(DetectionResult.run("broken beat", broken))
        // half-time with a soft 808 kick and loud bass
        val soft = TestTrack(20.0, start = 0.5, softKick = true, kick = setOf(0, 10), snare = setOf(8), hats = (0 until 16 step 2).toSet(), bass = setOf(3, 6, 13), bassGain = 0.3)
        // known weakness: a loud snare against a soft, clickless kick triggers too (on the snare)
        check(DetectionResult.run("half-time, soft kick, loud bass", soft), minRecall = 0.95, maxFalse = 16, maxMeanDelay = 0.02, maxDelay = 0.04)
    }

    @Test
    fun loudNoise() {
        // noise RMS 0.1 (about as loud as the music) and 0.2
        check(DetectionResult.run("noise 0.1", TestTrack(20.0, start = 0.5, noise = 0.1)), minRecall = 0.8, maxFalse = 2)
        check(DetectionResult.run("noise 0.2", TestTrack(20.0, start = 0.5, noise = 0.2)), minRecall = 0.6, maxFalse = 4, maxMeanDelay = 0.015, maxDelay = 0.04)
    }

    @Test
    fun tempoChanges() {
        val t = TestTrack(30.0, start = 0.5, tempo = listOf(0.0 to 120.0, 10.0 to 140.0, 20.0 to 96.0))
        check(DetectionResult.run("120 → 140 → 96 BPM", t), minRecall = 0.92)
    }

    @Test
    fun nothingInSilenceOrSteadyNoise() {
        val sr = 48000
        fun count(name: String, f: (Long) -> Float): Long {
            val a = MusicAnalyzer(sr)
            val buf = FloatArray(480)
            var pos = 0L
            while (pos < 20L * sr) {
                for (i in buf.indices) buf[i] = f(pos + i)
                a.process(buf, 0, buf.size)
                pos += buf.size
            }
            println("$name: ${a.triggers} triggers in 20 s")
            return a.triggers
        }
        assertEquals(0L, count("silence") { 0f })
        assertEquals(0L, count("room noise") { (0.001 * SyntheticBeat.hashNoise(it)).toFloat() })
        // loud hiss (-8 dBFS): its low band has few bins and fluctuates; a rare trigger gets through
        assertTrue(count("white noise") { (0.4 * SyntheticBeat.hashNoise(it)).toFloat() } <= 5)
        var lp = 0.0
        // a strong rumble (random walk) moves the low band like a slow kick now and then
        assertTrue(8L >= count("brown noise") { lp = 0.995 * lp + 0.05 * SyntheticBeat.hashNoise(it); lp.toFloat() })
        // (the tone's own start may count once)
        assertTrue(1L >= count("tone + hum") { (0.3 * kotlin.math.sin(2 * Math.PI * 440 * it / sr) + 0.2 * kotlin.math.sin(2 * Math.PI * 50 * it / sr)).toFloat() })
    }
}
