package de.soerface.raumlicht.export

import de.soerface.raumlicht.effects.EffectKind
import de.soerface.raumlicht.effects.EffectParams
import de.soerface.raumlicht.effects.EffectSpace
import de.soerface.raumlicht.effects.PathEffect
import de.soerface.raumlicht.effects.PathMode
import de.soerface.raumlicht.effects.PathSpec

/** The app's effects as an animation to export: a fresh instance, without music, taps and beats. */
object EffectGif {
    /** Why [kind] cannot be exported, or null. */
    fun problem(kind: EffectKind, path: PathSpec?): GifProblem? = when {
        kind == EffectKind.SPECTRUM -> GifProblem.NEEDS_MUSIC
        kind == EffectKind.PATH && path == null -> GifProblem.NOTHING_TO_SHOW
        else -> null
    }

    /** @param space the space of the selected view ([EffectSpace.forView]). */
    fun source(kind: EffectKind, params: EffectParams, space: EffectSpace, path: PathSpec? = null): GifSource {
        val effect = kind.create()
        if (effect is PathEffect) effect.spec = path
        // a path that runs once starts again with every round of the GIF
        val p = if (kind == EffectKind.PATH && params.pathMode == PathMode.ONCE) params.copy(pathMode = PathMode.LOOP) else params
        // a path starts at the first time it is asked for
        effect.render(0.0, space, p, IntArray(space.size))
        return GifSource(space.size, effect.loopSeconds(space, p), p.speedFactor) { t, out -> effect.render(t, space, p, out) }
    }
}
