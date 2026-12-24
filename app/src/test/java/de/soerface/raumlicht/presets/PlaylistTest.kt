package de.soerface.raumlicht.presets

import de.soerface.raumlicht.effects.ChaseEffect
import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectPlayer
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.ModSource
import de.soerface.raumlicht.effects.ModTarget
import de.soerface.raumlicht.effects.Modulation
import de.soerface.raumlicht.effects.SweepEffect
import de.soerface.raumlicht.playlist.PlaylistRunner
import de.soerface.raumlicht.rooms.LightPath
import de.soerface.raumlicht.rooms.PathPoint
import de.soerface.raumlicht.rooms.Playlist
import de.soerface.raumlicht.rooms.PlaylistEntry
import de.soerface.raumlicht.rooms.Preset
import de.soerface.raumlicht.rooms.Presets
import de.soerface.raumlicht.rooms.SavedPresets
import de.soerface.raumlicht.wled.LedFrame
import de.soerface.raumlicht.wled.LedOutput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PlaylistTest {
    @Test
    fun entriesPlayForTheirDurationsInOrder() {
        val r = PlaylistRunner(listOf(10.0, 5.0, 20.0), shuffle = false)
        assertEquals(0, r.start(100.0))
        assertEquals(-1, r.update(109.9))
        assertEquals(0.1, r.remaining(109.9), 1e-9)
        assertEquals(1, r.update(110.02))
        // scheduled from the switch time, no drift
        assertEquals(110.0, r.startedAt, 1e-9)
        assertEquals(-1, r.update(114.9))
        assertEquals(2, r.update(115.0))
        assertEquals(0, r.update(135.0))
        // next skips at once and restarts the timing
        assertEquals(1, r.next(136.0))
        assertEquals(136.0, r.startedAt, 1e-9)
        // starting from a given entry keeps the order from there
        assertEquals(2, r.start(0.0, first = 2))
        assertEquals(0, r.update(20.0))
        assertEquals(1, r.update(30.0))
    }

    @Test
    fun holdKeepsTheEntryUntilResumedOrNext() {
        val r = PlaylistRunner(listOf(10.0, 5.0), shuffle = false)
        r.start(0.0)
        r.pause(4.0)
        assertTrue(r.paused)
        // its time stands still: no switch however long it holds
        assertEquals(-1, r.update(100.0))
        assertEquals(6.0, r.remaining(100.0), 1e-9)
        // resumed: the 6 s left go on from now
        r.resume(100.0)
        assertFalse(r.paused)
        assertEquals(6.0, r.remaining(100.0), 1e-9)
        assertEquals(-1, r.update(105.9))
        assertEquals(1, r.update(106.0))
        // Next ends a hold
        r.pause(107.0)
        assertEquals(0, r.next(200.0))
        assertFalse(r.paused)
        assertEquals(0, r.current)
        assertEquals(1, r.update(210.0))
    }

    @Test
    fun crossfadeDefaultsToThreeSecondsAlsoForStoredPlaylistsThatNeverChangedIt() {
        assertEquals(3.0, Playlist().fadeSeconds, 1e-9)
        // stored by an older build with its default (1.5 s, not written: encodeDefaults = false)
        val old = Presets.decode("""{"presets":[],"playlist":{"entries":[{"presetId":"a"}]}}""")
        assertEquals(3.0, old.playlist.fadeSeconds, 1e-9)
        // a value the user chose stays
        val chosen = Presets.decode("""{"playlist":{"crossfade":2.0}}""")
        assertEquals(2.0, chosen.playlist.fadeSeconds, 1e-9)
        val cut = Presets.decode("""{"playlist":{"hardCut":true}}""")
        assertEquals(0.0, cut.playlist.fadeSeconds, 1e-9)
        // the round trip keeps a hard cut and does not write the default
        assertFalse(Presets.encode(SavedPresets()).contains("crossfade"))
    }

    @Test
    fun aClockJumpStartsTheNextEntryNow() {
        val r = PlaylistRunner(listOf(10.0, 10.0), shuffle = false)
        r.start(0.0)
        // the phone slept for a minute: the next entry starts now, not 50 s in the past
        assertEquals(1, r.update(60.0))
        assertEquals(60.0, r.startedAt, 1e-9)
        assertEquals(10.0, r.remaining(60.0), 1e-9)
    }

    @Test
    fun shufflePlaysEveryEntryOncePerRoundWithoutRepeats() {
        val n = 5
        val r = PlaylistRunner(List(n) { 1.0 }, shuffle = true, random = Random(42))
        val played = mutableListOf(r.start(0.0))
        var t = 0.0
        repeat(n * 40 - 1) {
            t += 1.0
            played += r.update(t)
        }
        for (round in played.chunked(n)) assertEquals(round.sorted(), (0 until n).toList())
        for (k in 1 until played.size) assertNotEquals("repeat at $k", played[k - 1], played[k])
        // and not always the same order
        assertTrue(played.chunked(n).toSet().size > 5)
        // a single entry repeats (nothing else to play)
        val one = PlaylistRunner(listOf(2.0), shuffle = true)
        assertEquals(0, one.start(0.0))
        assertEquals(0, one.update(2.0))
    }

    private class NullOutput(override val ledCount: Int) : LedOutput {
        override val lastFrame = MutableStateFlow(LedFrame.black(ledCount))
        override suspend fun show(frame: LedFrame) {}
        override fun release() {}
        override fun close() {}
    }

    @Test
    fun crossfadeBlendsFromTheOldEffectToTheNew() {
        val n = 30
        val space = EffectSpace(FloatArray(n) { it.toFloat() }, FloatArray(n))
        val player = EffectPlayer(space, NullOutput(n), CoroutineScope(Dispatchers.Unconfined))
        val red = object : de.soerface.raumlicht.effects.Effect {
            override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) = out.fill(0xFF0000)
        }
        val blue = object : de.soerface.raumlicht.effects.Effect {
            override fun render(t: Double, space: EffectSpace, params: EffectParams, out: IntArray) = out.fill(0x0000FF)
        }
        player.effect = red
        player.advance(1.0)
        player.crossfadeTo(blue, EffectParams(), 2.0)
        assertTrue(player.fading)
        assertEquals(0xFF0000, player.render()[0])
        // halfway: half of each (smoothstep(0.5) = 0.5)
        player.advance(1.0)
        assertEquals(0x800080, player.render()[0])
        // a quarter: mostly red (smooth start)
        val p2 = EffectPlayer(space, NullOutput(n), CoroutineScope(Dispatchers.Unconfined))
        p2.effect = red
        p2.crossfadeTo(blue, EffectParams(), 2.0)
        p2.advance(0.5)
        val c = p2.render()[0]
        assertTrue((c shr 16) and 0xFF > 0xC0)
        // done: only the new one, fade over
        player.advance(1.0)
        assertEquals(0x0000FF, player.render()[0])
        assertFalse(player.fading)
        // the new effect started at time 0 and runs on
        assertEquals(2.0, player.time, 1e-9)
        // a hard cut: no fade at all
        player.crossfadeTo(red, EffectParams(), 0.0)
        assertFalse(player.fading)
        assertEquals(0xFF0000, player.render()[0])

        // both run their own effect with their own time during the fade: real effects stay in range
        val p3 = EffectPlayer(space, NullOutput(n), CoroutineScope(Dispatchers.Unconfined))
        p3.effect = ChaseEffect()
        p3.crossfadeTo(SweepEffect(), EffectKind.SWEEP.defaults.copy(waves = 3f), 1.5)
        for (k in 0 until 10) {
            p3.advance(0.2)
            assertTrue(p3.render().all { it in 0..0xFFFFFF })
        }
    }

    @Test
    fun blendIsLinearPerChannel() {
        val out = IntArray(1)
        EffectPlayer.blend(intArrayOf(0x204060), intArrayOf(0x6040A0), 0.25f, out)
        assertEquals(0x304070, out[0])
        EffectPlayer.blend(intArrayOf(0x204060), intArrayOf(0x6040A0), 1f, out)
        assertEquals(0x6040A0, out[0])
    }

    @Test
    fun presetsSurviveSerialization() {
        val path = LightPath("p1", "Up", listOf(PathPoint(deviceId = "a", led = 3), PathPoint(free3D = true, x = 0.2f, y = 1f, z = -0.5f, color = 0x3060FF)))
        val saved = SavedPresets(
            presets = listOf(
                Preset("1", "Sunrise", "SWEEP", EffectKind.SWEEP.defaults.copy(waves = 1f, trail = 1f, inSpace = true, dir3Y = 1f, solid = false)),
                Preset(
                    "2", "Shells", "RIPPLE", EffectKind.RIPPLE.defaults.copy(origin3X = 0.3f),
                    origin3D = de.soerface.raumlicht.rooms.Anchor(3, listOf(de.soerface.raumlicht.rooms.LedRef("a", 4)), listOf(0.1f, 0f, -0.2f)),
                ),
                Preset("3", "Path", "PATH", EffectKind.PATH.defaults, pathId = "p1", path = path),
                Preset("4", "Beat", "SPIN", EffectKind.SPIN.defaults.copy(direction3D = Direction3D.UP, modulations = listOf(Modulation(ModSource.BEAT, ModTarget.SIZE, 0.7f)))),
            ),
            playlist = Playlist(listOf(PlaylistEntry("1"), PlaylistEntry("3", 20f), PlaylistEntry("gone")), shuffle = true, crossfade = 2f, hardCut = false),
        )
        val back = Presets.decode(Presets.encode(saved))
        assertEquals(saved, back)
        assertEquals(listOf("1", "3"), back.playable.map { it.presetId })
        assertEquals(60f, back.playlist.entries[0].seconds)
        assertEquals(2.0, back.playlist.fadeSeconds, 1e-9)
        assertEquals(0.0, back.playlist.copy(hardCut = true).fadeSeconds, 1e-9)
        // unknown fields (a later version) are ignored, old effect names still resolve
        val later = """{"presets":[{"id":"9","name":"Old wave","kind":"WAVE","params":{"size":0.3,"loudness":1},"future":true}],"playlist":{"entries":[],"x":1}}"""
        val p = Presets.decode(later).presets.single()
        assertEquals(EffectKind.SWEEP, p.effectKind)
        assertEquals(0.3f, p.params.size)
    }

    @Test
    fun newPresetNamesAreUnique() {
        val existing = listOf(Preset("1", "Ripple", "RIPPLE", EffectParams()), Preset("2", "Ripple 2", "RIPPLE", EffectParams()))
        assertEquals("Ripple 3", Presets.newName("Ripple", existing))
        assertEquals("Sweep", Presets.newName("Sweep", existing))
    }
}
