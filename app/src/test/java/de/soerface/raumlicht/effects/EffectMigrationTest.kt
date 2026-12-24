package de.soerface.raumlicht.effects

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.max

/** The merged effects look like the old ones with migrated settings (compared with [LegacyEffects]). */
class EffectMigrationTest {
    private fun channels(c: Int) = intArrayOf((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF)

    /** Largest channel difference over all LEDs and the given times. */
    private fun maxDiff(old: Effect, oldP: EffectParams, new: Effect, newP: EffectParams, s: EffectSpace, times: List<Double>, newTime: (Double) -> Double = { it }): Int {
        val a = IntArray(s.size)
        val b = IntArray(s.size)
        var worst = 0
        for (t in times) {
            old.render(t, s, oldP, a)
            new.render(newTime(t), s, newP, b)
            for (i in 0 until s.size) {
                val ca = channels(a[i])
                val cb = channels(b[i])
                for (k in 0..2) worst = max(worst, abs(ca[k] - cb[k]))
            }
        }
        return worst
    }

    private val times = (0 until 40).map { it * 0.173 }

    @Test
    fun waveBecomesSweepWithTheSameFrames() {
        for ((name, g) in Scenes3D.all()) {
            val s = Scenes3D.space(g)
            for (size in listOf(0f, 0.2f, 0.4f, 0.7f, 0.95f)) {
                for (dir in Direction3D.entries) {
                    val old = EffectMigration.OLD_DEFAULTS.getValue("WAVE").copy(size = size, direction3D = dir)
                    val new = EffectMigration.params("WAVE", old)
                    val d = maxDiff(LegacyWaveEffect(), old, SweepEffect(), new, s, times)
                    assertTrue("$name size $size $dir: off by $d", d <= 1)
                }
            }
        }
    }

    @Test
    fun riseBecomesSweepUpWithinTolerance() {
        for ((name, g) in Scenes3D.all() + ("helix" to Scenes3D.shape(Layout3DShape.HELIX))) {
            val s = Scenes3D.space(g)
            for (size in listOf(0.1f, 0.35f, 0.8f)) {
                for (dir in listOf(Direction3D.UP, Direction3D.DOWN)) {
                    for (speed in listOf(0.5f, 0.8f)) {
                        val old = EffectMigration.OLD_DEFAULTS.getValue("RISE").copy(size = size, direction3D = dir, speed = speed)
                        val new = EffectMigration.params("RISE", old, s.maxY - s.minY)
                        // effect time runs at the speed factor: the same real time gives each its own effect time
                        val d = maxDiff(LegacyRiseEffect(), old, SweepEffect(), new, s, times) { t -> t * new.speedFactor / old.speedFactor }
                        // Sweep's narrowest band is 4 % of the room: Rise's narrowest in flat rooms get a bit wider
                        val clamped = (0.05f + 0.3f * size) * (s.maxY - s.minY) < SweepEffect.bandWidth(0f)
                        if (!clamped) assertTrue("$name size $size $dir speed $speed: off by $d", d <= 2)
                    }
                }
            }
        }
    }

    @Test
    fun nebulaBecomesPlasmaIn3D() {
        val s = Scenes3D.space(Scenes3D.room())
        val old = EffectMigration.OLD_DEFAULTS.getValue("PLASMA3D")
        assertEquals(0, maxDiff(LegacyPlasma3DEffect(), old, PlasmaEffect(), EffectMigration.params("PLASMA3D", old), s, times))
    }

    @Test
    fun sphereBecomesRippleWithTheSameShellPositions() {
        val s = Scenes3D.space(Scenes3D.room())
        val old = EffectMigration.OLD_DEFAULTS.getValue("SPHERE").copy(origin3X = 0.3f, origin3Y = 0.6f, origin3Z = 0.5f)
        val new = EffectMigration.params("SPHERE", old)
        // the first shell (before repeats differ): same radius over real time, about the same width
        val oldE = LegacySphereEffect(autoPeriod = 1000.0)
        val newE = RippleEffect(autoPeriod = 1000.0)
        val a = IntArray(s.size)
        val b = IntArray(s.size)
        for (t in listOf(0.5, 1.0, 1.5)) {
            oldE.render(t * old.speedFactor, s, old, a)
            newE.render(t * new.speedFactor, s, new, b)
            val pa = (0 until s.size).maxBy { channels(a[it]).sum() }
            val pb = (0 until s.size).maxBy { channels(b[it]).sum() }
            fun dist(i: Int) = kotlin.math.sqrt((s.x[i] - 0.3f).let { it * it } + (s.y[i] - 0.6f).let { it * it } + (s.z[i] - 0.5f).let { it * it })
            assertEquals("t $t", dist(pa), dist(pb), 0.03f)
        }
    }

    @Test
    fun savedSettingsMigrateWithoutLoss() {
        val wave = EffectParams(size = 0.3f, palette = EffectPalette.NEON, direction3D = Direction3D.UP)
        val sweep = EffectParams(size = 0.2f, color = 0xFF0000)
        val sphere = EffectParams(size = 0.5f, origin3X = 0.2f)
        val nebula = EffectParams(size = 0.6f)

        // Wave selected: Sweep gets Wave's settings, Sweep's own become a leftover (preset)
        val r = EffectMigration.migrate("WAVE", mapOf("SWEEP" to sweep, "WAVE" to wave, "SPHERE" to sphere, "PLASMA3D" to nebula, "FIRE" to EffectParams(size = 0.9f)))
        assertEquals(EffectKind.SWEEP, r.kind)
        assertTrue(r.params.getValue(EffectKind.SWEEP).waves > 1f)
        assertEquals(EffectPalette.NEON, r.params.getValue(EffectKind.SWEEP).palette)
        assertEquals(0.2f, r.params.getValue(EffectKind.RIPPLE).origin3X)
        assertEquals(0.6f, r.params.getValue(EffectKind.PLASMA).size)
        assertEquals(0.9f, r.params.getValue(EffectKind.FIRE).size)
        assertEquals(listOf("Sweep"), r.leftovers.map { it.first })
        assertEquals(sweep, r.leftovers[0].third)

        // something else selected: Sweep keeps its own, Wave becomes a leftover
        val r2 = EffectMigration.migrate("FIRE", mapOf("SWEEP" to sweep, "WAVE" to wave))
        assertEquals(EffectKind.FIRE, r2.kind)
        assertEquals(sweep, r2.params[EffectKind.SWEEP])
        assertEquals(listOf("Wave"), r2.leftovers.map { it.first })
        assertEquals(EffectKind.SWEEP, r2.leftovers[0].second)

        // the selected old effect without saved settings: its old defaults, converted
        val r3 = EffectMigration.migrate("RISE", emptyMap())
        assertEquals(EffectKind.SWEEP, r3.kind)
        val rise = r3.params.getValue(EffectKind.SWEEP)
        assertEquals(1f, rise.dir3Y)
        assertEquals(1f, rise.trail)
        assertEquals(EffectPalette.WARM, rise.palette)
        assertTrue(r3.leftovers.isEmpty())

        assertEquals(EffectKind.PLASMA, EffectKind.fromSaved("PLASMA3D"))
        assertEquals(EffectKind.RIPPLE, EffectKind.fromSaved("SPHERE"))
        assertEquals(null, EffectKind.fromSaved("NOPE"))
    }
}
