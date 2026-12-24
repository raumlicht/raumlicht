package de.soerface.raumlicht.effects

import kotlinx.serialization.Serializable

/**
 * A reaction to the music: one live input ([source]) moves one thing of the effect ([target])
 * by [amount]. They are part of [EffectParams] (so presets keep them); without them an effect
 * uses its kind's defaults ([EffectKind.musicDefaults]) until the user picks its reactions
 * ([EffectParams.reactionsSet]). The [EffectPlayer] applies them per frame from its [ModInputs]
 * (see [MusicReaction] for what each pair does). With no music ([ModInputs.live] = 0: off, or
 * silence) everything plays as set.
 */
@Serializable
data class Modulation(
    val source: ModSource,
    val target: ModTarget,
    /** 0..1: how far the input moves the target (for beat, tempo and palette: how often, see [MusicReaction]). */
    val amount: Float = 0.5f,
)

@Serializable
enum class ModSource { LEVEL, BASS, BEAT, HIGHS, TEMPO, BAR }

@Serializable
enum class ModTarget { BRIGHTNESS, SIZE, SPEED, TRIGGER, SPARKLE, PALETTE }

/** How an effect follows beats ([MusicReaction.BEAT]). */
enum class BeatMode {
    NONE,
    /** Each beat fires something ([Effect.trigger]): a ring, a band, the path's light. */
    TRIGGER,
    /** The effect moves in steps, one per beat (quick, then still): Chase, Spin, Rainbow, Sweep's wave train. */
    STEP,
}

/** The reactions offered in the app, each a [source] → [target] pair. */
enum class MusicReaction(val label: String, val source: ModSource, val target: ModTarget, val help: String) {
    BEAT("Beat", ModSource.BEAT, ModTarget.TRIGGER, "Fires on the beat (or steps along with it)"),
    TEMPO("Tempo", ModSource.TEMPO, ModTarget.SPEED, "Speed locked to the tempo"),
    BASS_BRIGHTNESS("Bass → light", ModSource.BASS, ModTarget.BRIGHTNESS, "Bass punches the brightness"),
    BASS_SIZE("Bass → size", ModSource.BASS, ModTarget.SIZE, "Bass makes it bigger"),
    LEVEL_BRIGHTNESS("Volume → light", ModSource.LEVEL, ModTarget.BRIGHTNESS, "Louder is brighter"),
    LEVEL_SIZE("Volume → size", ModSource.LEVEL, ModTarget.SIZE, "Louder is bigger"),
    SPARKLE("Highs → sparkle", ModSource.HIGHS, ModTarget.SPARKLE, "Hi-hats and cymbals flash single LEDs"),
    PALETTE("Palette per bar", ModSource.BAR, ModTarget.PALETTE, "Next palette on the bar"),
    ;

    /** True for reactions whose amount is a rate (how often), not an intensity. */
    val isRate: Boolean get() = this == BEAT || this == TEMPO || this == PALETTE

    /** What [amount] means, for the slider. */
    fun describe(amount: Float): String = when (this) {
        BEAT -> when (Modulations.beatDivision(amount)) { 1 -> "every beat"; 2 -> "every 2 beats"; else -> "every bar" }
        TEMPO -> when (Modulations.tempoBeats(amount)) { 4.0 -> "1 round per bar"; 2.0 -> "per 2 beats"; 1.0 -> "per beat"; 0.5 -> "2 per beat"; else -> "4 per beat" }
        PALETTE -> when (Modulations.paletteBars(amount)) { 1 -> "every bar"; 2 -> "every 2 bars"; else -> "every 4 bars" }
        else -> "${(amount * 100).toInt()} %"
    }

    fun matches(m: Modulation): Boolean = m.source == source && m.target == target

    fun of(amount: Float) = Modulation(source, target, amount)

    companion object {
        fun of(m: Modulation): MusicReaction? = entries.firstOrNull { it.matches(m) }
    }
}

/**
 * The live inputs of a frame, from the music (see `music.MusicReactor`). Level, bass and highs
 * are 0..1 after auto-gain; [beat] is 1 on a beat, decaying; [beats] counts the beats (a new
 * value = a beat now). [live] (0..1) fades the music in and out: 0 when it is off, silent or not
 * recognized, then the effects play as set.
 */
class ModInputs(var level: Float = 0f, var bass: Float = 0f, var beat: Float = 0f) {
    var live = 0f
    var highs = 0f
    /** The beat clock runs (a tempo was found): tempo, phase and bars are valid. */
    var locked = false
    /** Beats are coming (one in the last seconds, or the clock runs): beat-driven effects follow them. */
    var beating = false
    var bpm = 0f
    /** Seconds per beat (the tempo's, else the last interval between beats; 0 before any). */
    var beatPeriod = 0.0
    /** Beats so far; it changes on each beat. */
    var beats = 0L
    /** Bars so far (a new one starts when [beatInBar] is 0). */
    var bars = 0L
    /** Place of the last beat in its bar, 0..3. */
    var beatInBar = 0
    /** 0..1 from the last beat to the next. */
    var beatPhase = 0f
    /** Spectrum bands, low to high, 0..1, and their held peaks. */
    val bands = FloatArray(BANDS)
    val peaks = FloatArray(BANDS)

    fun of(source: ModSource): Float = when (source) {
        ModSource.LEVEL -> level
        ModSource.BASS -> bass
        ModSource.BEAT -> beat
        ModSource.HIGHS -> highs
        ModSource.TEMPO -> if (locked) 1f else 0f
        ModSource.BAR -> if (beatInBar == 0) beat else 0f
    }

    fun copyFrom(o: ModInputs) {
        level = o.level; bass = o.bass; beat = o.beat; live = o.live; highs = o.highs; locked = o.locked; beating = o.beating
        bpm = o.bpm; beatPeriod = o.beatPeriod; beats = o.beats; bars = o.bars; beatInBar = o.beatInBar
        beatPhase = o.beatPhase
        o.bands.copyInto(bands)
        o.peaks.copyInto(peaks)
    }

    companion object {
        const val BANDS = 16
        val NONE = ModInputs()
    }
}

object Modulations {
    /** The modulations [params] uses with an effect of [kind]: its own, or the kind's defaults if never set. */
    fun effective(params: EffectParams, kind: EffectKind?): List<Modulation> =
        if (params.reactionsSet || kind == null) params.modulations else kind.musicDefaults

    /** [base] with [mods] applied for [inputs] (size, speed; the palette moved on by [paletteShift]); the same object if nothing changes. */
    fun apply(base: EffectParams, inputs: ModInputs, mods: List<Modulation> = base.modulations, paletteShift: Int = 0): EffectParams {
        if (mods.isEmpty() && paletteShift == 0) return base
        var size = base.size
        var speed = base.speed
        val live = inputs.live.coerceIn(0f, 1f)
        if (live > 0f) {
            for (i in mods.indices) {
                val m = mods[i]
                val k = inputs.of(m.source) * m.amount.coerceIn(0f, 1f) * live
                when (m.target) {
                    ModTarget.SIZE -> size += (1f - size) * k
                    ModTarget.SPEED -> if (m.source != ModSource.TEMPO) speed += (1f - speed) * k
                    else -> {}
                }
            }
        }
        // palette steps: a custom palette is the first of the cycle, then the built-in ones
        val n = EffectPalette.entries.size
        var palette = base.palette
        var custom = base.custom
        if (paletteShift != 0) {
            if (custom != null) {
                val k = Math.floorMod(paletteShift, n + 1)
                if (k != 0) { custom = null; palette = EffectPalette.entries[k - 1] }
            } else palette = EffectPalette.entries[Math.floorMod(base.palette.ordinal + paletteShift, n)]
        }
        return if (size == base.size && speed == base.speed && palette == base.palette && custom === base.custom) base
        else base.copy(size = size, speed = speed, palette = palette, custom = custom)
    }

    /** Brightness factor 0..1 for [inputs]: per brightness modulation 1 - amount + amount * input (faded in by [ModInputs.live]). */
    fun brightness(params: EffectParams, inputs: ModInputs, mods: List<Modulation> = params.modulations): Float {
        var f = 1f
        val live = inputs.live.coerceIn(0f, 1f)
        if (live <= 0f) return 1f
        for (i in mods.indices) {
            val m = mods[i]
            if (m.target != ModTarget.BRIGHTNESS) continue
            val a = m.amount.coerceIn(0f, 1f) * live
            f *= 1f - a + a * inputs.of(m.source)
        }
        return f
    }

    /** Beat reaction: fire on every beat (1), every 2nd (2) or once per bar (4). */
    fun beatDivision(amount: Float): Int = when {
        amount >= 0.67f -> 1
        amount >= 0.34f -> 2
        else -> 4
    }

    /** Tempo reaction: beats per round of the effect, from slow to fast: 4 (a bar), 2, 1, 1/2 or 1/4 (4 rounds per beat). */
    fun tempoBeats(amount: Float): Double = when {
        amount >= 0.8f -> 0.25
        amount >= 0.6f -> 0.5
        amount >= 0.4f -> 1.0
        amount >= 0.2f -> 2.0
        else -> 4.0
    }

    /** Palette reaction: bars per palette step: 1, 2 or 4. */
    fun paletteBars(amount: Float): Int = when {
        amount >= 0.67f -> 1
        amount >= 0.34f -> 2
        else -> 4
    }

    fun find(mods: List<Modulation>, source: ModSource, target: ModTarget): Modulation? {
        for (i in mods.indices) if (mods[i].source == source && mods[i].target == target) return mods[i]
        return null
    }
}
