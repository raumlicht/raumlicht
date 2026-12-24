package de.soerface.raumlicht.mapping3d

import de.soerface.raumlicht.calibration.sim.Layout3DShape
import de.soerface.raumlicht.calibration.sim.VirtualLayout3D
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Why LEDs stay amber on a real walk (docs/3d-mapping.md, "As built: round 2"): runs
 * [RealisticWalkSim] scenarios and prints, after some views, how many LEDs are located and why
 * the others are not, plus how well the uncertainty estimate predicts the true error.
 * Opt-in: `SIM_STUDY=1 ./gradlew testDebugUnitTest --tests '*StuckAmberStudyTest*' -i`
 */
class StuckAmberStudyTest {
    private class Scenario(val label: String, val make: (VirtualLayout3D, Long) -> RealisticWalkSim)

    private val scenarios = listOf(
        Scenario("ideal (0.2 px, exact lens, 20° steps)") { l, s ->
            RealisticWalkSim(l, s, noisePx = 0.2..0.2, focalError = 0.0, extraK1 = 0.0, stepDegrees = 20.0..20.0, missRate = 0.0)
        },
        Scenario("noise 1-2 px only") { l, s -> RealisticWalkSim(l, s, focalError = 0.0, extraK1 = 0.0) },
        Scenario("lens errors only (0.3 px)") { l, s -> RealisticWalkSim(l, s, noisePx = 0.3..0.3) },
        Scenario("realistic (1-2 px, f +4 %, k1 +0.03)") { l, s -> RealisticWalkSim(l, s) },
        Scenario("realistic, 2-3 px (blur)") { l, s -> RealisticWalkSim(l, s, noisePx = 2.0..3.0) },
        Scenario("realistic, small steps 8-12°") { l, s -> RealisticWalkSim(l, s, stepDegrees = 8.0..12.0) },
    )

    /**
     * The owner's complaint: "many stay amber no matter how many pictures". Back and forth over
     * a 100° arc of the tree, 24 views: how many LEDs that are in ≥ 2 views are located by the
     * round-1 rule (≥ 10°, RMS < 2.5 px) and by the uncertainty rule, as views are added.
     */
    @Test
    fun moreViewsOfTheSameSide() {
        assumeTrue("set SIM_STUDY=1 to run", System.getenv("SIM_STUDY") == "1")
        val lay = VirtualLayout3D.create(Layout3DShape.TREE, 139)
        for ((label, noise) in listOf("1-2 px" to 1.0..2.0, "2-3 px" to 2.0..3.0)) {
            for (seed in 1L..3L) {
                val sim = RealisticWalkSim(lay, seed, noisePx = noise)
                val rec = Reconstructor(lay.size)
                val line = StringBuilder("arc $label seed $seed:")
                for (k in 0 until 24) {
                    // 0, 20, 40, ..., 100, 80, ... (with the sim's random height, distance, aim)
                    val phase = k % 10
                    val az = (if (phase <= 5) phase else 10 - phase) * 20.0 + sim.let { 0.0 }
                    val u = rec.addView(sim.observe(sim.poseAt(az)).first)
                    if (k + 1 in setOf(4, 8, 12, 16, 24)) {
                        val multi = u.leds.count { it.views >= 2 }
                        val old = u.leds.count { legacyReason(it) == "ok" }
                        line.append(" | ${k + 1} views: in 2+ views $multi, old rule $old, new rule ${u.counts.located}")
                    }
                }
                println(line)
            }
        }
    }

    @Test
    fun study() {
        assumeTrue("set SIM_STUDY=1 to run", System.getenv("SIM_STUDY") == "1")
        for (shape in listOf(Layout3DShape.TREE, Layout3DShape.HELIX)) {
            val lay = VirtualLayout3D.create(shape, 139)
            for (sc in scenarios) {
                val agg = HashMap<Int, MutableList<String>>()
                for (seed in 1L..3L) {
                    val sim = sc.make(lay, seed)
                    val rec = Reconstructor(lay.size)
                    for (k in 1..14) {
                        val (obs, _) = sim.next()
                        val u = rec.addView(obs)
                        if (k in setOf(4, 14)) agg.getOrPut(k) { ArrayList() } += summarize(u, rec.result(), lay)
                    }
                }
                println("== $shape, ${sc.label}")
                for ((k, lines) in agg.toSortedMap()) println("  after $k views:\n" + lines.joinToString("\n") { "    $it" })
            }
        }
    }

    companion object {
        /** One line: counts, why LEDs are not located, residuals and how the uncertainty compares with the truth. */
        fun summarize(u: ReconstructionUpdate, map: LedMap3D, lay: VirtualLayout3D): String {
            val leds = u.leds
            val multi = leds.filter { it.views >= 2 }
            val notLocated = leds.filter { it.status != LedStatus.LOCATED }
            val legacy = notLocated.groupingBy { legacyReason(it) }.eachCount().toSortedMap()
            val issues = notLocated.groupingBy { it.issue }.eachCount()
            fun med(xs: List<Double>) = xs.filter { it.isFinite() }.sorted().let { if (it.isEmpty()) Double.NaN else it[it.size / 2] }
            val err = trueErrors(map, lay)
            val ratio = med(multi.filter { it.uncertaintyCm.isFinite() }.mapNotNull { s -> err[s.index]?.let { it / s.uncertaintyCm } })
            val located = leds.filter { it.status == LedStatus.LOCATED }.mapNotNull { err[it.index] }
            return ("linked %d/%d | located %d (old rule %d) one-view %d unseen %d | old-rule reasons %s | issues %s | 2+view LEDs: rms med %.2f px, angle med %.0f°, unc med %.2f cm, true/unc %.2f | located true err mean %.2f max %.2f cm")
                .format(
                    u.linkedViews.size, u.views.size, u.counts.located, leds.count { legacyReason(it) == "ok" }, u.counts.oneView, u.counts.unseen, legacy, issues,
                    med(multi.map { it.reprojectionErrorPx }), med(multi.map { it.rayAngleDegrees }), med(multi.map { it.uncertaintyCm }),
                    ratio, located.average(), located.maxOrNull() ?: Double.NaN,
                )
        }

        /** Why the round-1 rule (≥ 2 views, ≥ 10°, RMS < 2.5 px) would not locate it. */
        fun legacyReason(s: LedState): String = when {
            s.views == 0 -> if (s.seenInPendingView) "pending" else "unseen"
            s.views == 1 -> "1view"
            s.uncertaintyCm == Double.POSITIVE_INFINITY -> "untriangulated"
            s.rayAngleDegrees < 10 && s.reprojectionErrorPx >= 2.5 -> "angle+rms"
            s.rayAngleDegrees < 10 -> "angle<10"
            s.reprojectionErrorPx >= 2.5 -> "rms>=2.5"
            else -> "ok"
        }

        /** True 3D error per measured LED (cm) after a similarity alignment on the LEDs in ≥ 2 views. */
        fun trueErrors(map: LedMap3D, lay: VirtualLayout3D): Map<Int, Double> {
            val use = map.leds.filter { it.views >= 2 }.ifEmpty { return emptyMap() }
            if (use.size < 6) return emptyMap()
            val src = use.map { it.position * 100.0 }
            val dst = use.map { lay.positions[it.index] }
            val (rot, t, scale) = Mapping3DTestSupport.similarity(src, dst)
            return map.leds.filter { !it.estimated }.associate { l -> l.index to ((rot * (l.position * 100.0)) * scale + t - lay.positions[l.index]).norm }
        }
    }
}
