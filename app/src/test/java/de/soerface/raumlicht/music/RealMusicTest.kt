package de.soerface.raumlicht.music

import de.soerface.raumlicht.effects.Render3D
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.awt.BasicStroke
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Beat and tempo tracking on real music as a phone hears it at a party (see [RealAudio],
 * [Degradation]): each track of the test audio folder, clean and degraded, streamed through the
 * app's whole chain ([MusicAnalyzer] in 10 ms blocks, [MusicReactor] at 50 fps) and compared with
 * the reference beats. Skipped without the test audio (`RAUMLICHT_TEST_AUDIO`).
 *
 * Measures per track and variant:
 * - **F beats**: F-measure (±70 ms) of the beats the reactions fire (Beat reactions), from 5 s on;
 * - **F clock**: the same for the beat clock's beats while it is locked (what Tempo reactions like
 *   Breathe follow: the phase wrapping around);
 * - **tempo ok / ×2 ÷2 / wrong / none**: share of the time (sampled every 0.5 s) the shown BPM is
 *   within 4 % of the reference tempo, an octave off, otherwise off, or not shown at all;
 * - **lock**: when the correct tempo is first shown, s.
 *
 * Writes the table to app/build/effects3d/real-music.txt and a plot per track and variant
 * (app/build/effects3d/real-music-<track>-<variant>.png). `RAUMLICHT_TEST_TRACKS` and
 * `RAUMLICHT_TEST_VARIANTS` (comma-separated) pick a subset.
 */
class RealMusicTest {
    class Run(
        val track: String,
        val variant: String,
        val fired: DoubleArray,
        val clock: DoubleArray,
        /** BPM shown (0: none) and the confidence, every [SAMPLE] s. */
        val bpm: FloatArray,
        val confidence: FloatArray,
        /** Onset strength (the tempo tracker's), the maximum per 10 ms block. */
        val onset: FloatArray,
    )

    class Metrics(
        val track: String,
        val variant: String,
        val fBeats: Double,
        val pBeats: Double,
        val rBeats: Double,
        val fClock: Double,
        val ok: Double,
        val octave: Double,
        val wrong: Double,
        val none: Double,
        val lockAt: Double,
    ) {
        fun row() = "| %-22s | %-10s | %5.2f (P %.2f R %.2f) | %5.2f | %5.1f %% | %5.1f %% | %5.1f %% | %5.1f %% | %6s |".format(
            track, variant, fBeats, pBeats, rBeats, fClock, ok * 100, octave * 100, wrong * 100, none * 100,
            if (lockAt.isNaN()) "never" else "%.1f s".format(lockAt))

        companion object {
            const val HEADER = "| track                  | variant    | F beats (P, R)         | F clock | tempo ok | ×2 / ÷2 | wrong   | none    | lock   |\n" +
                "|------------------------|------------|------------------------|---------|----------|---------|---------|---------|--------|"
        }
    }

    @Test
    fun realMusic() {
        val dir = RealAudio.dir()
        assumeTrue("no test audio (RAUMLICHT_TEST_AUDIO)", dir != null)
        val only = System.getenv("RAUMLICHT_TEST_TRACKS")?.split(',')?.map { it.trim() }?.toSet()
        val variants = System.getenv("RAUMLICHT_TEST_VARIANTS")?.split(',')?.map { it.trim() }?.toSet()
            .let { v -> Degradation.ALL.filter { v == null || it.name in v } }
        val names = RealAudio.tracks(dir!!, only)
        assumeTrue("no tracks with reference beats in $dir", names.isNotEmpty())
        val tracks = names.map { RealAudio.load(dir, it) }
        val pool = Executors.newFixedThreadPool(minOf(Runtime.getRuntime().availableProcessors(), 8))
        val jobs = tracks.flatMap { t -> variants.map { v -> t to v } }.map { (t, v) -> pool.submit<Pair<Run, Metrics>> { val r = run(t, v); r to metrics(t, r) } }
        val results = jobs.map { it.get() }
        pool.shutdown()
        val table = StringBuilder()
        table.appendLine(Metrics.HEADER)
        for ((_, m) in results) table.appendLine(m.row())
        // averages per variant
        table.appendLine()
        table.appendLine("Mean over tracks:")
        table.appendLine(Metrics.HEADER)
        for (v in variants) {
            val ms = results.map { it.second }.filter { it.variant == v.name }
            val lock = ms.map { it.lockAt }.filter { !it.isNaN() }
            table.appendLine(Metrics("(${ms.size} tracks)", v.name, ms.map { it.fBeats }.average(), ms.map { it.pBeats }.average(), ms.map { it.rBeats }.average(),
                ms.map { it.fClock }.average(), ms.map { it.ok }.average(), ms.map { it.octave }.average(), ms.map { it.wrong }.average(),
                ms.map { it.none }.average(), if (lock.size == ms.size) lock.average() else Double.NaN).row())
        }
        val perf = benchmark(tracks.first())
        table.appendLine()
        table.appendLine("Analysis: %.0f ns per hop (%.2f %% of real time at 48 kHz, one desktop core)".format(perf, perf / (256 / 48000.0 * 1e9) * 100))
        println(table)
        val out = File("build/effects3d/real-music.txt")
        out.parentFile.mkdirs()
        out.writeText(table.toString())
        for ((r, m) in results) plot(tracks.first { it.name == r.track }, r, m)
        println("table: ${out.absolutePath}")

        // the tester's track must be followed under moderate degradation
        for ((_, m) in results) {
            if (m.variant == "party") {
                assertTrue("${m.track} party: tempo ok ${m.ok}", m.ok >= MIN_OK_ALL)
                assertTrue("${m.track} party: F beats ${m.fBeats}", m.fBeats >= MIN_F_ALL)
            }
            if (m.track != "further_existence") continue
            if (m.variant in setOf("clean", "phone", "phone+20dB", "phone+10dB", "party")) {
                assertTrue("${m.track} ${m.variant}: tempo ok ${m.ok}", m.ok >= MIN_OK)
                assertTrue("${m.track} ${m.variant}: F beats ${m.fBeats}", m.fBeats >= MIN_F)
                assertTrue("${m.track} ${m.variant}: F clock ${m.fClock}", m.fClock >= MIN_F)
            }
        }
    }

    /** With `RAUMLICHT_DUMP_DEGRADED=variant,…`: writes those variants as WAV into <test audio>/degraded/ (for offline study). */
    @Test
    fun dumpDegraded() {
        val dir = RealAudio.dir()
        val want = System.getenv("RAUMLICHT_DUMP_DEGRADED")?.split(',')?.map { it.trim() }?.toSet()
        assumeTrue(dir != null && want != null)
        val out = File(dir, "degraded").apply { mkdirs() }
        for (name in RealAudio.tracks(dir!!)) {
            val t = RealAudio.load(dir, name)
            for (d in Degradation.ALL.filter { it.name in want!! }) {
                val pcm = ShortArray(t.samples.size)
                PhoneMic(t, d).render(pcm, 0, pcm.size)
                RealAudio.writeWav(File(out, "$name.${d.name}.wav"), t.sampleRate, pcm)
            }
        }
    }

    companion object {
        const val SAMPLE = 0.5
        const val TOLERANCE = 0.07
        const val EVAL_FROM = 5.0
        /** Thresholds for the tester's track (clean to "party": it reaches ~0.93-0.95 and 96-99 %). */
        const val MIN_OK = 0.9
        const val MIN_F = 0.88
        /** … and for every track at the "party" (0.86-0.98, 86-98 %). */
        const val MIN_OK_ALL = 0.75
        const val MIN_F_ALL = 0.8

        /** Streams [d] of [track] through the analyzer (10 ms blocks) and the reactor (50 fps), as in the app. */
        fun run(track: RealAudio.Track, d: Degradation): Run {
            val sr = track.sampleRate
            val mic = PhoneMic(track, d)
            val a = MusicAnalyzer(sr)
            val st = MusicState()
            val r = MusicReactor()
            val block = sr / 100
            val buf = ShortArray(block)
            val fired = ArrayList<Double>()
            val clock = ArrayList<Double>()
            val bpm = FloatArray((track.seconds / SAMPLE).toInt())
            val conf = FloatArray(bpm.size)
            val onset = FloatArray(track.samples.size / block)
            var pos = 0
            var seen = 0L
            var prevPhase = 0f
            var prevLocked = false
            var frame = 0
            while (true) {
                val now = frame * 0.02
                if ((now * sr).toInt() > track.samples.size) break
                while (pos + block <= now * sr) {
                    mic.render(buf, pos, block)
                    var m = 0f
                    // per hop: the onset strength (the analyzer runs ~1.9 hops per block)
                    val hop = a.hop
                    var k = 0
                    while (k < block) {
                        val n = minOf(hop, block - k)
                        a.process(buf, k, n)
                        m = maxOf(m, a.onsetStrength)
                        k += n
                    }
                    onset[pos / block] = m
                    pos += block
                }
                a.publish(st)
                st.clockOffset = 0.0
                val i = r.update(now, st, on = true)
                if (i.beats != seen) { seen = i.beats; fired += now }
                if (i.locked && prevLocked && i.beatPhase < prevPhase - 0.5f) clock += now
                prevPhase = i.beatPhase
                prevLocked = i.locked
                val s = (now / SAMPLE).toInt()
                if (s < bpm.size && abs(now - s * SAMPLE) < 1e-6) {
                    bpm[s] = if (i.locked) i.bpm else 0f
                    conf[s] = st.confidence
                }
                frame++
            }
            return Run(track.name, d.name, fired.toDoubleArray(), clock.toDoubleArray(), bpm, conf, onset)
        }

        /** Matches [est] to [ref] one to one within ±[TOLERANCE] from [EVAL_FROM] s on: precision, recall, F. */
        fun fMeasure(est: DoubleArray, ref: DoubleArray): Triple<Double, Double, Double> {
            val e = est.filter { it >= EVAL_FROM }
            val g = ref.filter { it >= EVAL_FROM }
            var i = 0
            var j = 0
            var hits = 0
            while (i < e.size && j < g.size) {
                val d = e[i] - g[j]
                when {
                    abs(d) <= TOLERANCE -> { hits++; i++; j++ }
                    d < 0 -> i++
                    else -> j++
                }
            }
            val p = if (e.isEmpty()) 0.0 else hits.toDouble() / e.size
            val r = if (g.isEmpty()) 0.0 else hits.toDouble() / g.size
            return Triple(p, r, if (p + r > 0) 2 * p * r / (p + r) else 0.0)
        }

        fun metrics(track: RealAudio.Track, r: Run): Metrics {
            val (p, rc, f) = fMeasure(r.fired, track.beats)
            val fc = fMeasure(r.clock, track.beats).third
            var ok = 0; var oct = 0; var wrong = 0; var none = 0; var n = 0
            var lockAt = Double.NaN
            for (s in r.bpm.indices) {
                val t = s * SAMPLE
                val ref = track.tempoAt(t)
                if (ref.isNaN()) continue
                n++
                val b = r.bpm[s]
                if (b <= 0f) { none++; continue }
                val q = b / ref
                when {
                    abs(q - 1) < 0.04 -> { ok++; if (lockAt.isNaN()) lockAt = t }
                    abs(q - 2) < 0.08 || abs(q - 0.5) < 0.02 -> oct++
                    else -> wrong++
                }
            }
            val nn = n.coerceAtLeast(1).toDouble()
            return Metrics(track.name, r.variant, f, p, rc, fc, ok / nn, oct / nn, wrong / nn, none / nn, lockAt)
        }

        /** Analysis time per hop, ns: 60 s of [track] ("phone+10dB") on one thread, after a warm-up. */
        fun benchmark(track: RealAudio.Track): Double {
            val sr = track.sampleRate
            val n = minOf(track.samples.size, 60 * sr)
            val pcm = ShortArray(n)
            PhoneMic(track, Degradation("phone+10dB", phone = true, snrDb = 10.0)).render(pcm, 0, n)
            var best = Double.MAX_VALUE
            repeat(3) {
                val a = MusicAnalyzer(sr)
                val block = sr / 100
                val t0 = System.nanoTime()
                var pos = 0
                while (pos + block <= n) { a.process(pcm, pos, block); pos += block }
                val ns = (System.nanoTime() - t0).toDouble() / (n / a.hop)
                best = minOf(best, ns)
            }
            return best
        }

        /** BPM over the whole track, and three 12 s windows with the onset strength and the beats. */
        fun plot(track: RealAudio.Track, r: Run, m: Metrics) {
            val w = 1800
            val bpmH = 220
            val winH = 170
            val wins = 3
            val img = BufferedImage(w, 40 + bpmH + 20 + wins * (winH + 20), BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            g.setRenderingHint(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON)
            g.color = Color(0x16, 0x16, 0x1A)
            g.fillRect(0, 0, w, img.height)
            val amber = Color(0xFF, 0xB5, 0x47)
            val cyan = Color(0x50, 0xC8, 0xE8)
            Render3D.label(g, "${track.name} · ${r.variant} · F beats %.2f (P %.2f R %.2f), F clock %.2f, tempo ok %.0f %%, ×2/÷2 %.0f %%, wrong %.0f %%, none %.0f %%, lock %s"
                .format(m.fBeats, m.pBeats, m.rBeats, m.fClock, m.ok * 100, m.octave * 100, m.wrong * 100, m.none * 100,
                    if (m.lockAt.isNaN()) "never" else "%.1f s".format(m.lockAt)), 8, 22, amber)
            // BPM panel
            val y0 = 40
            g.color = Color(0x1C, 0x1C, 0x22)
            g.fillRect(0, y0, w, bpmH)
            val total = track.seconds
            fun xAll(t: Double) = (t / total * w).roundToInt()
            fun yBpm(b: Double) = y0 + bpmH - 2 - ((b - 50) / 170 * (bpmH - 4)).coerceIn(0.0, bpmH - 4.0).roundToInt()
            g.color = Color(0x30, 0x30, 0x38)
            for (b in listOf(60.0, 90.0, 120.0, 150.0, 180.0)) g.drawLine(0, yBpm(b), w, yBpm(b))
            for (b in listOf(60.0, 90.0, 120.0, 150.0, 180.0)) Render3D.label(g, "${b.toInt()}", 2, yBpm(b) - 2, Color(255, 255, 255, 90))
            for (s in r.bpm.indices) {
                val t = s * SAMPLE
                val ref = track.tempoAt(t)
                val x = xAll(t)
                if (!ref.isNaN()) { g.color = Color(255, 255, 255, 200); g.fillRect(x, yBpm(ref) - 1, 2, 2) }
                if (r.bpm[s] > 0f) { g.color = amber; g.fillRect(x, yBpm(r.bpm[s].toDouble()) - 2, 2, 4) }
                else { g.color = Color(0xE0, 0x50, 0x50, 120); g.fillRect(x, y0 + bpmH - 6, 2, 6) }
                // confidence as a faint bar at the top
                g.color = Color(0x60, 0xD0, 0x90, 160)
                g.fillRect(x, y0, 2, (r.confidence[s].coerceIn(0f, 1f) * 20).roundToInt())
            }
            Render3D.label(g, "BPM: white reference, amber shown, red: none; green at the top: confidence", 40, y0 + 14)
            for (k in 0 until wins) {
                val t0 = total * (k + 1) / (wins + 1) - 6
                val t1 = t0 + 12
                val py = y0 + bpmH + 20 + k * (winH + 20)
                g.color = Color(0x1C, 0x1C, 0x22)
                g.fillRect(0, py, w, winH)
                fun x(t: Double) = ((t - t0) / (t1 - t0) * w).roundToInt()
                val b0 = (t0 * 100).toInt().coerceAtLeast(0)
                val b1 = (t1 * 100).toInt().coerceAtMost(r.onset.size)
                var mx = 1e-6f
                for (b in b0 until b1) mx = maxOf(mx, r.onset[b])
                g.color = Color(0x60, 0xD0, 0x90)
                g.stroke = BasicStroke(1f)
                var px = -1; var pv = 0
                for (b in b0 until b1) {
                    val xx = x(b / 100.0)
                    val yy = py + winH - 30 - (r.onset[b] / mx * (winH - 60)).roundToInt()
                    if (px >= 0) g.drawLine(px, pv, xx, yy)
                    px = xx; pv = yy
                }
                g.stroke = BasicStroke(2f)
                g.color = Color.WHITE
                for (b in track.beats) if (b in t0..t1) g.drawLine(x(b), py + 2, x(b), py + 18)
                g.color = amber
                for (b in r.fired) if (b in t0..t1) g.fillOval(x(b) - 4, py + 22, 8, 8)
                g.color = cyan
                for (b in r.clock) if (b in t0..t1) g.drawLine(x(b), py + winH - 18, x(b), py + winH - 2)
                Render3D.label(g, "%.0f-%.0f s · white: reference beats, amber: beats fired, cyan: clock beats (Tempo), green: onset strength".format(t0, t1), 8, py + winH - 22)
            }
            g.dispose()
            Render3D.write(img, File("build/effects3d/real-music-${track.name}-${r.variant}.png"))
        }
    }
}
