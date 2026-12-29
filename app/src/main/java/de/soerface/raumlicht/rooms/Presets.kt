package de.soerface.raumlicht.rooms

import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectMigration
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectSpace
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A saved effect: its kind and all its parameters, named, stored per room.
 *
 * Positions survive recalibration ([Anchors]): the origins are stored as anchors besides the
 * plain values in [params] (which are used when the anchors cannot be resolved, e.g. all their
 * devices were removed). [frame2D] turns a 2D direction along when a new 2D map is turned. 3D
 * directions are kept as they are: they are relative to the room's up (gravity) and front, which
 * a recalibration keeps.
 *
 * The Path effect's path is referenced by [pathId] and embedded as [path] (with its own anchors),
 * so the preset still plays if the path was deleted or changed since.
 */
@Serializable
data class Preset(
    val id: String,
    val name: String,
    /** [EffectKind] name (old, merged names are read too, see [EffectKind.fromSaved]). */
    val kind: String,
    val params: EffectParams,
    val origin2D: Anchor? = null,
    val origin3D: Anchor? = null,
    val frame2D: Anchor? = null,
    val pathId: String? = null,
    val path: LightPath? = null,
) {
    val effectKind: EffectKind? get() = EffectKind.fromSaved(kind)
}

/** An entry of the playlist: a preset (by id) shown for [seconds]. */
@Serializable
data class PlaylistEntry(
    val presetId: String,
    val seconds: Float = DEFAULT_SECONDS,
) {
    companion object {
        const val DEFAULT_SECONDS = 60f
        const val MIN_SECONDS = 5f
        const val MAX_SECONDS = 30f * 60f
    }
}

/** The room's playlist: presets in order, with a crossfade between them. */
@Serializable
data class Playlist(
    val entries: List<PlaylistEntry> = emptyList(),
    val shuffle: Boolean = false,
    /** Seconds of the crossfade from one preset to the next. */
    val crossfade: Float = DEFAULT_CROSSFADE,
    /** Switch without a crossfade. */
    val hardCut: Boolean = false,
    /**
     * With music on (and a beat found): switch every this many bars, on the bar, instead of
     * after the entries' durations (0 = off). Without a beat the durations count.
     */
    val bars: Int = 0,
) {
    /** Seconds of the transition actually used. */
    val fadeSeconds: Double get() = if (hardCut) 0.0 else crossfade.coerceIn(0f, MAX_CROSSFADE).toDouble()

    companion object {
        /**
         * 3 s (was 1.5 s until 0.1.87). Stored playlists keep only values the user changed
         * (`encodeDefaults = false`), so a playlist on the old default gets the new one.
         */
        const val DEFAULT_CROSSFADE = 3f
        const val MAX_CROSSFADE = 10f

        /** Bars per preset offered with music (0 = by time). */
        val BAR_OPTIONS = listOf(0, 4, 8, 16, 32)

        /** The transitions offered: 0 = hard cut. */
        val CROSSFADE_OPTIONS = listOf(0f, 1f, 3f, 5f)
    }
}

/** What is stored per room: its presets and its playlist. */
@Serializable
data class SavedPresets(
    val presets: List<Preset> = emptyList(),
    val playlist: Playlist = Playlist(),
    val version: Int = 1,
) {
    fun preset(id: String?): Preset? = presets.firstOrNull { it.id == id }

    /** The playlist's entries whose preset exists. */
    val playable: List<PlaylistEntry> get() = playlist.entries.filter { e -> presets.any { it.id == e.presetId } }
}

object Presets {
    val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    fun encode(p: SavedPresets): String = JSON.encodeToString(SavedPresets.serializer(), p)

    fun decode(text: String): SavedPresets = JSON.decodeFromString(SavedPresets.serializer(), text)

    /** The 2D anchor frame of [space] (its normalized map positions). */
    fun frame2D(space: EffectSpace, addressing: RoomAddressing): AnchorFrame? =
        if (space.size == addressing.total) AnchorFrame(space.u, space.v, null, addressing) else null

    /** The 3D anchor frame of [space], null without a 3D map. */
    fun frame3D(space: EffectSpace, addressing: RoomAddressing): AnchorFrame? =
        if (space.is3D && space.size == addressing.total) AnchorFrame(space.x, space.y, space.z, addressing) else null

    /** A preset of [kind] with [params] in [space], anchored to its LEDs. */
    fun capture(
        id: String,
        name: String,
        kind: EffectKind,
        params: EffectParams,
        space: EffectSpace,
        addressing: RoomAddressing,
        path: LightPath? = null,
    ): Preset {
        val f2 = frame2D(space, addressing)
        val f3 = frame3D(space, addressing)
        val usesOrigin2D = kind.usesOrigin
        val usesOrigin3D = kind.usesOrigin3D
        return Preset(
            id = id,
            name = name,
            kind = kind.name,
            params = params,
            origin2D = if (usesOrigin2D && f2 != null) Anchors.create(f2, floatArrayOf(params.originX, params.originY)) else null,
            origin3D = if (usesOrigin3D && f3 != null) Anchors.create(f3, floatArrayOf(params.origin3X, params.origin3Y, params.origin3Z)) else null,
            frame2D = if (kind.usesDirection && f2 != null) Anchors.create(f2, floatArrayOf(0.5f, 0.5f)) else null,
            pathId = if (kind == EffectKind.PATH) path?.id else null,
            path = if (kind == EffectKind.PATH) path else null,
        )
    }

    /** [preset]'s parameters in [space]: its anchored positions resolved from the LEDs' current positions. */
    fun resolve(preset: Preset, space: EffectSpace, addressing: RoomAddressing): EffectParams {
        var p = if (preset.kind in EffectMigration.MERGED) EffectMigration.params(preset.kind, preset.params, space.maxY - space.minY) else preset.params
        val f2 = frame2D(space, addressing)
        val f3 = frame3D(space, addressing)
        if (f2 != null) {
            preset.origin2D?.let { Anchors.resolve(it, f2) }?.let { fit -> p = p.copy(originX = fit.point[0], originY = fit.point[1]) }
            preset.frame2D?.let { Anchors.resolve(it, f2) }?.let { fit ->
                // (u, v) has y down: a turn by +a there turns the screen angle by -a
                val turn = Math.toDegrees(fit.angle.toDouble()).toFloat()
                fun turned(deg: Float) = (((deg - turn) % 360f) + 360f) % 360f
                // with a direction of the map's own, [EffectParams.angle] is only the 3D view's: it stays
                p = if (p.mapAngle == null) p.copy(angle = turned(p.angle)) else p.copy(mapAngle = turned(p.mapAngle))
            }
        }
        if (f3 != null) {
            preset.origin3D?.let { Anchors.resolve(it, f3) }?.let { fit -> p = p.copy(origin3X = fit.point[0], origin3Y = fit.point[1], origin3Z = fit.point[2]) }
        }
        return p
    }

    /**
     * [params] of [kind] made in [old] moved to [new] (after a recalibration: same LEDs, new
     * positions), like a preset saved before and applied after.
     */
    fun relocate(kind: EffectKind, params: EffectParams, old: EffectSpace, new: EffectSpace, addressing: RoomAddressing): EffectParams =
        resolve(capture("", "", kind, params, old, addressing), new, addressing)

    /** A new preset's name: the effect's label with the first free number ("Ripple 2"). */
    fun newName(label: String, existing: List<Preset>): String {
        if (existing.none { it.name == label }) return label
        var n = 2
        while (existing.any { it.name == "$label $n" }) n++
        return "$label $n"
    }
}
