package de.soerface.raumlicht.wled

import kotlinx.serialization.Serializable

/** Subset of WLED's `/json/info` response. Unknown fields are ignored. */
@Serializable
data class WledInfo(
    val ver: String = "",
    val vid: Long = 0,
    val name: String = "",
    val leds: Leds = Leds(),
    val arch: String = "",
    val mac: String = "",
    val ip: String = "",
    val brand: String = "",
    val product: String = "",
    /** True while WLED receives realtime data (DDP, E1.31, ...) and shows it. */
    val live: Boolean = false,
    /** Realtime mode in words, e.g. "DDP" (empty when not live). */
    val lm: String = "",
    /** IP address the realtime data comes from. */
    val lip: String = "",
) {
    @Serializable
    data class Leds(
        /** Total number of LEDs across all segments. */
        val count: Int = 0,
        /** Whether the strip has an RGBW (white) channel. */
        val rgbw: Boolean = false,
        val fps: Int = 0,
        /** Estimated current draw in mA. */
        val pwr: Int = 0,
        /** Configured current limit in mA (0 = disabled). */
        val maxpwr: Int = 0,
    )
}

/** Subset of WLED's `/json/state` response. */
@Serializable
data class WledState(
    val on: Boolean = false,
    /** Master brightness 0..255. */
    val bri: Int = 0,
)

/** WLED's `/json/nodes`: other WLED instances it heard of. */
@Serializable
data class WledNodes(val nodes: List<WledNode> = emptyList())

@Serializable
data class WledNode(
    val name: String = "",
    val ip: String = "",
    val type: Int = 0,
    val vid: Long = 0,
)
