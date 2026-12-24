package de.soerface.raumlicht.rooms

/**
 * The example paths the demo rooms come with: a light that spirals up the tree and goes across to
 * the shelf (3D room), or runs along the strips (2D demos), with four colours and a slow-down in
 * the middle.
 */
object DemoPaths {
    private const val AMBER = 0xFF8C10
    private const val PINK = 0xFF2060
    private const val BLUE = 0x3060FF
    private const val GREEN = 0x20FF80

    /** Points on device [deviceId] at its LEDs [leds]. */
    private fun on(deviceId: String, leds: List<Int>) = leds.map { PathPoint(deviceId = deviceId, led = it) }

    /** Four colour bands along the points and a slow-down around the middle one (free points keep theirs). */
    private fun styled(points: List<PathPoint>, slowAt: Int = points.size / 2): List<PathPoint> {
        val colors = listOf(AMBER, PINK, BLUE, GREEN)
        return points.mapIndexed { k, p ->
            if (!p.snapped) p else p.copy(
                color = colors[(k * colors.size / points.size).coerceAtMost(colors.size - 1)],
                speed = when (kotlin.math.abs(k - slowAt)) {
                    0 -> 0.12f
                    1 -> 0.25f
                    else -> 0.7f
                },
            )
        }
    }

    /**
     * A free point off to the side, travelled fast: the light shoots out of view (in space for the
     * 3D room, beside the map in 2D) and comes back.
     */
    private fun far(color: Int, p: PathPoint) = p.copy(color = color, speed = 2.5f, width = 0.15f)

    /** The example for room [r] (by its id), or null for rooms that are not demos. */
    fun forRoom(r: Room): SavedPaths? {
        val ids = r.devices.map { it.id }
        val points = when (r.id) {
            // tree (150 LEDs, a spiral of 3.2 turns: a point every 12 LEDs is a quarter turn), slow at
            // its top, then out to a point 1 m behind the room (fast) and back to the shelf's lowest row
            "demo3d" -> if (ids.size >= 3) {
                val tree = styled(on(ids[0], (2..146 step 12).toList()), slowAt = 11).map { it.copy(width = 0.06f) }
                val shelf = styled(on(ids[2], listOf(4, 18, 32)), slowAt = -9).map { it.copy(color = GREEN, width = 0.1f) }
                tree + far(BLUE, PathPoint(free3D = true, x = 0.3f, y = 0.9f, z = -1.0f)) + shelf
            } else null
            "demo" -> styled(on(ids[0], (0..60 step 15).toList()) + far(BLUE, PathPoint(u = 1.15f, v = 0.1f)) + on(ids[0], (75..135 step 15).toList() + 149))
            "demo2" -> if (ids.size >= 2) {
                styled(on(ids[0], (0..125 step 25).toList() + 149) + far(BLUE, PathPoint(u = 0.5f, v = -0.25f)) + on(ids[1], (0..80 step 20).toList() + 99))
            } else null
            else -> null
        } ?: return null
        val path = LightPath(id = "demo", name = if (r.id == "demo3d") "Up the tree" else "Along the strip", points = points)
        return SavedPaths(listOf(path), selected = path.id)
    }
}
