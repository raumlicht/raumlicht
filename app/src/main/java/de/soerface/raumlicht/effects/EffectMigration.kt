package de.soerface.raumlicht.effects

import kotlin.math.ln

/**
 * Settings of the effects that were merged (build 0.1.82 and earlier) into the current ones:
 *
 * - **Wave** → [EffectKind.SWEEP] with several waves: same wavelength, crests as wide as half of
 *   it (the same cos² profile), the same direction in space.
 * - **Rise** → [EffectKind.SWEEP] with a single band up (or down) through the room, the palette and
 *   a full trail; band width and speed converted (Rise measured the band in room heights and took
 *   3 s per pass, Sweep measures in effect units and takes 2.5 s).
 * - **Sphere** → [EffectKind.RIPPLE] (shells in 3D): same centre, palette, about the same shell
 *   width and expansion speed.
 * - **Nebula** (PLASMA3D) → [EffectKind.PLASMA] (3D noise with a 3D map): the same.
 */
object EffectMigration {
    val MERGED: Map<String, EffectKind> = mapOf(
        "WAVE" to EffectKind.SWEEP,
        "RISE" to EffectKind.SWEEP,
        "SPHERE" to EffectKind.RIPPLE,
        "PLASMA3D" to EffectKind.PLASMA,
    )

    /** What the merged effects were called in the app (for presets made from their settings). */
    val OLD_LABELS = mapOf("WAVE" to "Wave", "RISE" to "Rise", "SPHERE" to "Sphere", "PLASMA3D" to "Nebula")

    /**
     * The parameters [p] saved for effect [name] (an old or a current kind name) as parameters of
     * the kind it is now. [heightRange]: the room's LED height range in 3D effect units
     * ([EffectSpace.maxY] - [EffectSpace.minY]), for Rise's band width (1 if unknown).
     */
    fun params(name: String, p: EffectParams, heightRange: Float = 1f): EffectParams = when (name) {
        "WAVE" -> {
            val d = p.direction3D
            val lambda = 0.12f + 0.8f * p.size.coerceIn(0f, 1f)
            p.copy(
                waves = 1f / lambda,
                size = sizeForBandWidth(lambda / 2f),
                solid = false,
                trail = 0f,
                inSpace = true, dir3X = d.dx, dir3Y = d.dy, dir3Z = d.dz,
                angle = angleOf(d) ?: p.angle,
            )
        }
        "RISE" -> {
            val down = p.direction3D == Direction3D.DOWN
            val range = if (heightRange.isFinite() && heightRange > 1e-4f) heightRange else 1f
            val riseWidth = 0.05f + 0.3f * p.size.coerceIn(0f, 1f)
            p.copy(
                waves = 1f,
                size = sizeForBandWidth(riseWidth * range),
                solid = false,
                trail = 1f,
                inSpace = true, dir3X = 0f, dir3Y = if (down) -1f else 1f, dir3Z = 0f,
                angle = if (down) 270f else 90f,
                speed = withFactor(p.speed, SweepEffect.PERIOD / 3.0),
            )
        }
        "SPHERE" -> p.copy(
            size = (p.size.coerceIn(0f, 1f) * 0.15f / 0.17f),
            speed = withFactor(p.speed, 0.35 / RippleEffect.RING_SPEED),
        )
        else -> p
    }

    /** Result of [migrate]: the selected kind, the parameters per current kind, and old settings that had to give way. */
    class Result(
        val kind: EffectKind?,
        val params: Map<EffectKind, EffectParams>,
        /** (old effect label, its kind now, its converted parameters) of settings not kept as the kind's parameters. */
        val leftovers: List<Triple<String, EffectKind, EffectParams>>,
    )

    /**
     * Saved effect settings ([selected] kind name and parameters per kind name, old names too) in
     * the current kinds. When an old effect and the one it merged into both have settings, the
     * selected one's (or else the current kind's own) win; the others come back as [Result.leftovers]
     * (the app makes presets of them), so nothing is lost.
     */
    fun migrate(selected: String?, saved: Map<String, EffectParams>, heightRange: Float = 1f): Result {
        val params = LinkedHashMap<EffectKind, EffectParams>()
        val leftovers = ArrayList<Triple<String, EffectKind, EffectParams>>()
        // current kinds first, then the selected old one overrides, then other old ones fill gaps
        for ((name, p) in saved) EffectKind.entries.firstOrNull { it.name == name }?.let { params[it] = p }
        val selectedOld = selected?.takeIf { it in MERGED }
        val order = saved.keys.filter { it in MERGED }.sortedBy { if (it == selectedOld) 0 else 1 }
        for (name in order) {
            val kind = MERGED.getValue(name)
            val converted = params(name, saved.getValue(name), heightRange)
            val own = params[kind]
            when {
                name == selectedOld -> {
                    own?.let { leftovers += Triple(kind.label, kind, it) }
                    params[kind] = converted
                }
                own == null -> params[kind] = converted
                else -> leftovers += Triple(OLD_LABELS.getValue(name), kind, converted)
            }
        }
        // the selected old effect without saved settings: its defaults, converted
        if (selectedOld != null && selectedOld !in saved) {
            val kind = MERGED.getValue(selectedOld)
            params[kind]?.let { leftovers += Triple(kind.label, kind, it) }
            params[kind] = params(selectedOld, OLD_DEFAULTS.getValue(selectedOld), heightRange)
        }
        return Result(EffectKind.fromSaved(selected), params, leftovers)
    }

    /** The defaults the merged effects had. */
    val OLD_DEFAULTS = mapOf(
        "WAVE" to EffectParams(size = 0.4f, palette = EffectPalette.OCEAN, direction3D = Direction3D.RIGHT),
        "RISE" to EffectParams(size = 0.35f, palette = EffectPalette.WARM, direction3D = Direction3D.UP),
        "SPHERE" to EffectParams(size = 0.35f, palette = EffectPalette.NEON),
        "PLASMA3D" to EffectParams(size = 0.5f, speed = 0.4f, palette = EffectPalette.NEON),
    )

    /** The size giving Sweep's band half width [w] (clamped to what the slider reaches). */
    fun sizeForBandWidth(w: Float): Float = ((w - 0.04f) / 0.36f).coerceIn(0f, 1f)

    /** The speed setting whose factor is [factor] times that of [speed] (see [EffectParams.speedFactor]). */
    fun withFactor(speed: Float, factor: Double): Float = (speed + (ln(factor) / ln(4.0) / 2.0).toFloat()).coerceIn(0f, 1f)

    /** The map angle of a direction in the front plane (null for to front / to back). */
    private fun angleOf(d: Direction3D): Float? = when (d) {
        Direction3D.RIGHT -> 0f
        Direction3D.UP -> 90f
        Direction3D.LEFT -> 180f
        Direction3D.DOWN -> 270f
        else -> null
    }
}
