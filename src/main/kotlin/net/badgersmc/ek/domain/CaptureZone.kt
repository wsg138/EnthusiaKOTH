package net.badgersmc.ek.domain

import org.bukkit.Location
import org.bukkit.World

/** The outline of a capture area seen from above, so the point can follow the shape of the arena's build. */
enum class CaptureShape {
    SQUARE, CIRCLE;

    /** Whether an offset of ([dx], [dz]) from the centre lies inside this shape reaching [half] blocks out. */
    fun covers(dx: Double, dz: Double, half: Double): Boolean = when (this) {
        SQUARE -> kotlin.math.abs(dx) <= half && kotlin.math.abs(dz) <= half
        CIRCLE -> dx * dx + dz * dz <= half * half
    }

    companion object {
        fun parse(raw: String?): CaptureShape? = entries.firstOrNull { it.name.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * A capture zone for KOTH: a square or circle across the ground, between two heights.
 */
data class CaptureZone(
    val id: String,
    val worldName: String,
    val corner1: Location,
    val corner2: Location,
    val radius: Double = 5.0, // used by MOVING family — radius around moving point
    val shape: CaptureShape = CaptureShape.SQUARE,
    val footprint: CaptureFootprint? = null,
) {
    val minX: Double get() = minOf(corner1.x, corner2.x)
    val maxX: Double get() = maxOf(corner1.x, corner2.x)
    val minY: Double get() = minOf(corner1.y, corner2.y)
    val maxY: Double get() = maxOf(corner1.y, corner2.y)
    val minZ: Double get() = minOf(corner1.z, corner2.z)
    val maxZ: Double get() = maxOf(corner1.z, corner2.z)
    val objectiveY: Double get() = (minY + maxY) / 2.0
    val radiusSq: Double get() = radius * radius

    val centerX: Double get() = (minX + maxX) / 2.0
    val centerZ: Double get() = (minZ + maxZ) / 2.0
    /** How far the shape reaches from the centre across the ground. */
    val halfWidth: Double get() = maxOf(maxX - minX, maxZ - minZ) / 2.0

    /** The capture area: the same edges the outline draws, within the zone's vertical bounds. */
    fun contains(loc: Location): Boolean {
        if (loc.world?.name != worldName) return false
        return loc.x in minX..maxX
                && loc.y in minOf(corner1.y, corner2.y)..maxOf(corner1.y, corner2.y)
                && loc.z in minZ..maxZ
                && (footprint?.covers(loc.x, loc.z) ?: shape.covers(loc.x - centerX, loc.z - centerZ, halfWidth))
    }

    fun verticalBounds(): Pair<Double, Double> =
        minOf(corner1.y, corner2.y) to maxOf(corner1.y, corner2.y)

    fun center(world: World): Location {
        val cx = (minX + maxX) / 2.0
        val cy = (minY + maxY) / 2.0
        val cz = (minZ + maxZ) / 2.0
        return Location(world, cx, cy, cz)
    }
}
