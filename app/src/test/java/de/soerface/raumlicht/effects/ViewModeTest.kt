package de.soerface.raumlicht.effects

import de.soerface.raumlicht.map.MapGeometry
import de.soerface.raumlicht.map.MapGeometry3D
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.cos
import kotlin.math.sin

/**
 * The room's 2D | 3D view decides, for every effect, which map it runs on (issue #7: with both a
 * 2D and a 3D map, switching effects sometimes lit the LEDs by their 3D positions although the
 * view was 2D, or the other way round).
 *
 * The oracles: a room with only the 2D map (what every effect must show in the 2D view) and a
 * room whose 2D map is just the 3D map's front view (what it must show in the 3D view, where the
 * separate 2D map must not matter). The room under test has both maps, deliberately unlike each
 * other: on the 2D map a zigzag lying flat, in 3D a helix standing up.
 */
class ViewModeTest {
    private class Sink(override val ledCount: Int) : LedOutput {
        override val lastFrame: StateFlow<LedFrame> = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() {}
        override fun close() {}
    }

    private val n = 60

    /** The 2D map: a zigzag of 6 rows of 10 lying wide (map coordinates, y down). */
    private val map2D = MapGeometry(
        FloatArray(n) { i -> val r = i / 10; val c = i % 10; (if (r % 2 == 0) c else 9 - c) * 30f },
        FloatArray(n) { i -> (i / 10) * 18f },
        300f, 120f,
    )

    /** The 3D map: a helix standing up, 1.2 m high (metres). */
    private val map3D = MapGeometry3D(
        FloatArray(n) { i -> 0.3f * cos(i * 0.45f) },
        FloatArray(n) { i -> i * 0.02f },
        FloatArray(n) { i -> 0.3f * sin(i * 0.45f) },
    )

    private val room = EffectSpace.of(map2D, map3D)
    private val only2D = EffectSpace.of(map2D)
    private val only3D = EffectSpace.of(map3D.frontProjection(), map3D)

    private fun player(space: EffectSpace, view3D: Boolean) =
        EffectPlayer(space, Sink(n), TestScope()).also { it.view3D = view3D }

    /** A fresh effect of [kind], ready to play (the path gets an example path over the LEDs). */
    private fun create(kind: EffectKind): Effect = kind.create().also {
        if (it is PathEffect) it.spec = Scenes3D.examplePath(n, step = 6)
    }

    private fun params(kind: EffectKind) = kind.defaults.copy(
        // positions that differ in 2D and 3D, and a direction set in space
        originX = 0.3f, originY = 0.4f, origin3X = 0.6f, origin3Y = 0.3f, origin3Z = 0.45f,
        angle = 30f, inSpace = kind.defaults.inSpace || kind == EffectKind.SWEEP, dir3X = 0f, dir3Y = 1f, dir3Z = 0f,
    )

    /** Runs [steps] on the players in lockstep and checks every frame of [under] against [oracle]. */
    private fun assertSameFrames(under: EffectPlayer, oracle: () -> EffectPlayer, steps: List<(EffectPlayer) -> Unit>, what: String) {
        val o = oracle()
        for ((k, step) in steps.withIndex()) {
            step(under)
            step(o)
            under.advance(0.05)
            o.advance(0.05)
            assertArrayEquals("$what, step $k", o.render(), under.render())
        }
    }

    @Test
    fun everyEffectRunsOnTheMapOfTheView() {
        for (kind in EffectKind.entries) {
            for (view3D in listOf(false, true)) {
                val p = player(room, view3D)
                val o = player(if (view3D) only3D else only2D, view3D)
                p.show(create(kind), params(kind))
                o.show(create(kind), params(kind))
                for (k in 0 until 40) {
                    p.advance(0.07)
                    o.advance(0.07)
                    assertArrayEquals("$kind in ${if (view3D) "3D" else "2D"}, frame $k", o.render(), p.render())
                }
            }
        }
    }

    @Test
    fun switchingEffectsIn2DWithA3DMapStaysOnThe2DMap() {
        val kinds = EffectKind.entries
        val steps = buildList<(EffectPlayer) -> Unit> {
            for (k in kinds) {
                add { it.show(create(k), params(k)) }
                repeat(5) { add { } }
            }
        }
        assertSameFrames(player(room, false), { player(only2D, false) }, steps, "2D")
    }

    @Test
    fun switchingEffectsIn3DStaysOnThe3DMap() {
        val kinds = EffectKind.entries.reversed()
        val steps = buildList<(EffectPlayer) -> Unit> {
            for (k in kinds) {
                add { it.show(create(k), params(k)) }
                repeat(5) { add { } }
            }
        }
        assertSameFrames(player(room, true), { player(only3D, true) }, steps, "3D")
    }

    @Test
    fun crossfadesUseTheMapOfTheViewForBothEffects() {
        // scenes (the playlist) crossfade: both the effect fading out and the new one follow the view
        for (view3D in listOf(false, true)) {
            val kinds = EffectKind.entries
            val steps = buildList<(EffectPlayer) -> Unit> {
                add { it.show(create(EffectKind.FIRE), params(EffectKind.FIRE)) }
                for (k in kinds) {
                    add { it.crossfadeTo(create(k), params(k), 0.4) }
                    repeat(4) { add { } }
                }
            }
            assertSameFrames(player(room, view3D), { player(if (view3D) only3D else only2D, view3D) }, steps, "crossfades in ${if (view3D) "3D" else "2D"}")
        }
    }

    @Test
    fun switchingTheViewDuringACrossfadeSwitchesBothEffects() {
        val p = player(room, true)
        p.show(create(EffectKind.RIPPLE), params(EffectKind.RIPPLE))
        p.advance(0.5)
        p.crossfadeTo(create(EffectKind.SPIN), params(EffectKind.SPIN), 2.0)
        p.advance(0.5)
        assertTrue(p.fading)
        // the oracle: the same fade in a room with only the 2D map
        val o = player(only2D, false)
        o.show(create(EffectKind.RIPPLE), params(EffectKind.RIPPLE))
        o.advance(0.5)
        o.crossfadeTo(create(EffectKind.SPIN), params(EffectKind.SPIN), 2.0)
        o.advance(0.5)
        // the view goes 2D in the middle of the fade: from the next frame on both effects run on the 2D map
        p.view3D = false
        for (k in 0 until 30) {
            p.advance(0.05)
            o.advance(0.05)
            assertArrayEquals("frame $k after the switch", o.render(), p.render())
        }
        assertFalse(p.fading)
        // and back to 3D
        val o3 = player(only3D, true)
        o3.show(create(EffectKind.SPIN), params(EffectKind.SPIN))
        o3.advance(p.time)
        p.view3D = true
        assertArrayEquals(o3.render(), p.render())
    }

    @Test
    fun theRenderSpaceFollowsTheView() {
        val p = player(room, true)
        assertSame(room, p.renderSpace)
        p.view3D = false
        assertSame(room.flat, p.renderSpace)
        assertFalse(p.renderSpace.is3D)
        // the 2D space of the room is its 2D map: same positions as a room with only that map
        assertArrayEquals(only2D.u, room.flat.u, 0f)
        assertArrayEquals(only2D.v, room.flat.v, 0f)
        assertArrayEquals(only2D.y, room.flat.y, 0f)
        // the same object every time (effects cache their geometry by it)
        assertSame(room.flat, room.forView(false))
        // without a 3D map there is only the 2D space
        assertSame(only2D, only2D.forView(true))
        assertSame(only2D, only2D.flat)
    }

    @Test
    fun theFlatSpaceKeepsTheRealSizeOfThe2DMap() {
        // 30 LEDs/m: the 2D map's metric size comes from the 3D map's LED spacing
        val line2D = MapGeometry(FloatArray(31) { it * 10f }, FloatArray(31) { 0f }, 300f, 10f)
        val line3D = Scenes3D.line(31, 0f, 0f, 0f, 0f, 1f, 0f)
        val s = EffectSpace.of(line2D, line3D)
        assertEquals(1f, s.flat.metresPerUnit, 0.02f)
        assertEquals(1f, EffectSpace.of(line2D).metresPerUnit, 0.02f)
    }

    /** Remembers whether it was ever rendered with parameters other than its own. */
    private class Probe(val size: Float, val wrong: AtomicInteger) : Effect {
        override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) {
            if (params.size != size) wrong.incrementAndGet()
        }
    }

    @Test
    fun switchingEffectsWhilePlayingNeverMixesEffectAndParameters() {
        // the player renders on its own thread; effect and parameters change from another
        val executor = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
        try {
            val p = EffectPlayer(room, Sink(n), scope, frameMillis = 0)
            val wrong = AtomicInteger()
            p.show(Probe(0.1f, wrong), EffectParams(size = 0.1f))
            p.start()
            val deadline = System.nanoTime() + 300_000_000L
            var k = 0
            while (System.nanoTime() < deadline) {
                val size = 0.2f + (k++ % 50) / 100f
                p.show(Probe(size, wrong), EffectParams(size = size))
                p.view3D = k % 2 == 0
            }
            p.stop()
            assertTrue(p.framesShown > 10)
            assertEquals("frames rendering an effect with another one's parameters", 0, wrong.get())
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun aTapInThe2DViewLightsAt2DPositions() {
        // tapLed (the 3D view) gives both positions; the 2D view uses the map's
        val p = player(room, false)
        val o = player(only2D, false)
        val pr = params(EffectKind.RIPPLE)
        p.show(RippleEffect(autoPeriod = 0.0), pr)
        o.show(RippleEffect(autoPeriod = 0.0), pr)
        p.tapLed(17)
        o.tap(only2D.u[17], only2D.v[17])
        for (k in 0 until 20) {
            p.advance(0.05)
            o.advance(0.05)
            assertArrayEquals(o.render(), p.render())
        }
        assertTrue(p.render().any { it != 0 })
    }

    @Test
    fun directionsInSpaceAreSeenFromTheFrontIn2DAndFlatOnesAreOnTheFrontViewIn3D() {
        val s = Scenes3D.space(Scenes3D.room())
        val p = EffectKind.SWEEP.defaults.copy(angle = 30f, inSpace = false)
        val a = Math.toRadians(30.0)
        val front = p.copy(inSpace = true, dir3X = cos(a).toFloat(), dir3Y = sin(a).toFloat(), dir3Z = 0f)
        val x = IntArray(s.size)
        val y = IntArray(s.size)
        for (t in listOf(0.0, 0.7, 1.9)) {
            // in 3D a flat direction is that direction on the front view, at the 3D positions
            SweepEffect().render(t, s, p, x)
            SweepEffect().render(t, s, front, y)
            assertArrayEquals(y, x)
            // in 2D a direction in space is seen from the front: up the map, ...
            val map = EffectSpace.of(Scenes3D.room().frontProjection())
            SweepEffect().render(t, s.flat, front.copy(angle = 200f), x)
            SweepEffect().render(t, map, p, y)
            assertArrayEquals(y, x)
            SweepEffect().render(t, s.flat, p.copy(angle = 200f, inSpace = true, dir3X = 0f, dir3Y = 1f, dir3Z = 0f), x)
            SweepEffect().render(t, map, p.copy(angle = 90f), y)
            assertArrayEquals(y, x)
            // ... and straight to the front or back has no direction there: the map's angle
            SweepEffect().render(t, s.flat, p.copy(inSpace = true, dir3X = 0f, dir3Y = 0.1f, dir3Z = -0.99f), x)
            SweepEffect().render(t, map, p, y)
            assertArrayEquals(y, x)
        }
    }
}
