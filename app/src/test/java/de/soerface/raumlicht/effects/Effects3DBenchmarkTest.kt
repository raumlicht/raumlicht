package de.soerface.raumlicht.effects

import de.soerface.raumlicht.calibration.sim.DemoScene3D
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory

/**
 * Micro-benchmark: every effect on 2000 LEDs (a room of four strips: tree, helix, shelf corner,
 * free-form), frames per second on this JVM, bytes allocated per frame, and a checksum of the
 * colours (so the work is not optimised away, and to compare runs).
 */
class Effects3DBenchmarkTest {
    @Test
    fun twoThousandLeds() {
        val layout = DemoScene3D.layout(2000, listOf(600, 1000, 1500))
        val g = Scenes3D.geometry(layout)
        val s = Scenes3D.space(g)
        val out = IntArray(s.size)
        val threads = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean
        val tid = Thread.currentThread().threadId()
        println("effect      ms/frame   frames/s   bytes/frame  checksum   (2000 LEDs, JVM)")
        var worst = 0.0
        for (kind in EffectKind.entries) {
            val effect = Scenes3D.create(kind, s.size)
            val p = kind.defaults
            // warm up (JIT), and the effect's buffers
            var t = 0.0
            repeat(400) { effect.render(t, s, p, out); t += 0.02 }
            val frames = 1000
            var checksum = 0L
            val bytes0 = threads?.getThreadAllocatedBytes(tid) ?: 0L
            val t0 = System.nanoTime()
            repeat(frames) {
                effect.render(t, s, p, out)
                t += 0.02
                checksum = checksum * 31 + out[it % out.size] + out[(it * 7) % out.size]
            }
            val ns = System.nanoTime() - t0
            val bytes = (threads?.getThreadAllocatedBytes(tid) ?: 0L) - bytes0
            val ms = ns / 1e6 / frames
            worst = maxOf(worst, ms)
            println("%-10s  %8.3f  %9.0f  %11d  %016x".format(kind.name, ms, 1000 / ms, bytes / frames, checksum))
            // no allocations per frame (a few bytes of measurement noise allowed)
            assertTrue("${kind.name} allocates ${bytes / frames} bytes per frame", bytes / frames < 64)
        }
        // the Path effect's set-up (curve, timing, nearest point per LED), once per path change
        val pe = Scenes3D.create(EffectKind.PATH, s.size) as PathEffect
        val b0 = System.nanoTime()
        repeat(5) { PathTrack.build(pe.spec!!, s) }
        println("PATH set-up (%d points, 2000 LEDs): %.1f ms".format(pe.spec!!.size, (System.nanoTime() - b0) / 5e6))
        // far below the 20 ms frame budget even on a phone several times slower
        assertTrue("slowest effect $worst ms per frame", worst < 5.0)
    }
}
