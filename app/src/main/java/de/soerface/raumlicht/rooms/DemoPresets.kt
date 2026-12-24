package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.effects.Direction3D
import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectPalette
import de.soerface.raumlicht.effects.EffectSpace

/**
 * The example presets and playlist the demo rooms come with, so presets and the playlist can be
 * tried without a strip. Entries are short (20 s) so the crossfades show up soon.
 */
object DemoPresets {
    /** The examples for room [r] in [space] (its LEDs by [addressing]), null for rooms that are not demos. */
    fun forRoom(r: Room, space: EffectSpace, addressing: RoomAddressing, paths: SavedPaths): SavedPresets? {
        if (!r.demo || space.size == 0) return null
        val list = ArrayList<Preset>()
        fun add(name: String, kind: EffectKind, params: de.soerface.raumlicht.effects.EffectParams, path: LightPath? = null) {
            list += Presets.capture("demo-${list.size + 1}", name, kind, params, space, addressing, path)
        }
        val sweep = EffectKind.SWEEP.defaults
        val path = paths.current
        if (space.is3D) {
            // the tree's top LED (the first device's highest) as a centre
            val top = (0 until (addressing.count(0).takeIf { addressing.size > 0 } ?: space.size)).maxByOrNull { space.y[it] } ?: 0
            add("Sunrise", EffectKind.SWEEP, sweep.copy(waves = 1f, solid = false, palette = EffectPalette.WARM, trail = 1f, size = 0.12f, speed = 0.35f, inSpace = true, dir3X = 0f, dir3Y = 1f, dir3Z = 0f, angle = 90f))
            add("Ocean waves", EffectKind.SWEEP, sweep.copy(waves = 3f, solid = false, palette = EffectPalette.OCEAN, size = 1f, inSpace = true, dir3X = Direction3D.RIGHT.dx, dir3Y = 0f, dir3Z = 0f))
            add("Shells from the tree top", EffectKind.RIPPLE, EffectKind.RIPPLE.defaults.copy(palette = EffectPalette.NEON, origin3X = space.x[top], origin3Y = space.y[top], origin3Z = space.z[top], originX = space.u[top], originY = space.v[top]))
            add("Nebula", EffectKind.PLASMA, EffectKind.PLASMA.defaults.copy(palette = EffectPalette.NEON))
            add("Campfire", EffectKind.FIRE, EffectKind.FIRE.defaults)
            add("Lighthouse", EffectKind.SPIN, EffectKind.SPIN.defaults)
            add("Spectrum", EffectKind.SPECTRUM, EffectKind.SPECTRUM.defaults)
            if (path != null) add(path.name, EffectKind.PATH, EffectKind.PATH.defaults, path)
        } else {
            val mid = space.nearest2D(0.5f, 0.5f).coerceAtLeast(0)
            add("Amber sweep", EffectKind.SWEEP, sweep.copy(angle = 0f, size = 0.3f, trail = 0.6f))
            add("Ocean waves", EffectKind.SWEEP, sweep.copy(waves = 4f, solid = false, palette = EffectPalette.OCEAN, size = 1f, angle = 30f))
            add("Ripples", EffectKind.RIPPLE, EffectKind.RIPPLE.defaults.copy(palette = EffectPalette.NEON, originX = space.u[mid], originY = space.v[mid]))
            add("Plasma", EffectKind.PLASMA, EffectKind.PLASMA.defaults)
            add("Spectrum", EffectKind.SPECTRUM, EffectKind.SPECTRUM.defaults.copy(inSpace = false, angle = 0f))
            if (path != null) add(path.name, EffectKind.PATH, EffectKind.PATH.defaults, path)
        }
        val entries = listOf(0, 1, 2, 3, list.size - 1).distinct().filter { it in list.indices }.map { PlaylistEntry(list[it].id, 20f) }
        return SavedPresets(list, Playlist(entries))
    }
}
